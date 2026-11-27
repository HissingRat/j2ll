package xyz.melodysky.ir.ssa;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import xyz.melodysky.ir.model.IrInstruction;
import xyz.melodysky.ir.model.IrOpcode;
import xyz.melodysky.ir.model.IrType;
import xyz.melodysky.ir.model.IrValue;

/** Materializes a descriptor consumed directly by a JVM lookup or adapter. */
final class MethodTypeArgumentLowering {
    private static final Set<String> PUBLIC_BOOTSTRAP_TYPES = Set.of(
            "java/lang/Object", "java/lang/String", "java/lang/Class",
            "java/lang/Boolean", "java/lang/Byte", "java/lang/Character", "java/lang/Short",
            "java/lang/Integer", "java/lang/Long", "java/lang/Float", "java/lang/Double", "java/lang/Void",
            "java/lang/invoke/MethodType", "java/lang/invoke/MethodHandle");

    static boolean supports(LdcInsnNode ldc, Type type) {
        if (!supportedDescriptor(type)) {
            return false;
        }
        AbstractInsnNode next = ldc.getNext();
        if (next instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKEVIRTUAL) {
            return (call.owner.equals("java/lang/invoke/MethodHandles$Lookup") && call.name.equals("findStatic")
                    && call.desc.equals("(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;"))
                    || (call.owner.equals("java/lang/invoke/MethodHandle") && call.name.equals("asType")
                    && call.desc.equals("(Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;"));
        }
        // A literal int[] can be built above the MethodType without reading or aliasing it.
        AbstractInsnNode array = afterIntConstant(next);
        if (!(array instanceof IntInsnNode allocation) || allocation.getOpcode() != Opcodes.NEWARRAY
                || allocation.operand != Opcodes.T_INT) {
            return false;
        }
        next = array.getNext();
        while (next != null && next.getOpcode() == Opcodes.DUP) {
            AbstractInsnNode store = afterIntConstant(afterIntConstant(next.getNext()));
            if (store == null || store.getOpcode() != Opcodes.IASTORE) {
                return false;
            }
            next = store.getNext();
        }
        return next instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKESTATIC
                && call.owner.equals("java/lang/invoke/MethodHandles") && call.name.equals("permuteArguments")
                && call.desc.equals("(Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;[I)Ljava/lang/invoke/MethodHandle;");
    }

    private static AbstractInsnNode afterIntConstant(AbstractInsnNode node) {
        if (node == null) {
            return null;
        }
        int opcode = node.getOpcode();
        boolean intConstant = (opcode >= Opcodes.ICONST_M1 && opcode <= Opcodes.ICONST_5)
                || opcode == Opcodes.BIPUSH || opcode == Opcodes.SIPUSH
                || (node instanceof LdcInsnNode ldc && ldc.cst instanceof Integer);
        return intConstant ? node.getNext() : null;
    }

    static boolean supportedDescriptor(Type type) {
        int parameterSlots = (type.getArgumentsAndReturnSizes() >> 2) - 1;
        return parameterSlots <= 255 && supportedType(type.getReturnType())
                && Arrays.stream(type.getArgumentTypes()).allMatch(MethodTypeArgumentLowering::supportedType);
    }

    static boolean supportedType(Type type) {
        Type element = type.getSort() == Type.ARRAY ? type.getElementType() : type;
        return element.getSort() != Type.OBJECT || PUBLIC_BOOTSTRAP_TYPES.contains(element.getInternalName());
    }

    static IrValue emit(Type type, ValueFactory values, List<IrInstruction> instructions) {
        IrValue returnClass = classObject(type.getReturnType(), values, instructions);
        Type[] parameters = type.getArgumentTypes();
        IrValue result = values.next(IrType.REFERENCE);
        if (parameters.length == 0) {
            instructions.add(IrInstruction.call(Optional.of(result), IrOpcode.CALL_STATIC, List.of(returnClass),
                    "java/lang/invoke/MethodType#methodType!(Ljava/lang/Class;)Ljava/lang/invoke/MethodType;"));
            return result;
        }
        IrValue count = values.next(IrType.I32);
        instructions.add(IrInstruction.constInt(count, parameters.length));
        IrValue classes = values.next(IrType.REFERENCE);
        instructions.add(IrInstruction.operation(Optional.of(classes), IrOpcode.NEW_ARRAY,
                List.of(count), "referenceArray:java/lang/Class"));
        for (int index = 0; index < parameters.length; index++) {
            IrValue parameter = classObject(parameters[index], values, instructions);
            IrValue slot = values.next(IrType.I32);
            instructions.add(IrInstruction.constInt(slot, index));
            instructions.add(IrInstruction.operation(Optional.empty(), IrOpcode.ARRAY_STORE_REF,
                    List.of(classes, slot, parameter), "reference"));
        }
        instructions.add(IrInstruction.call(Optional.of(result), IrOpcode.CALL_STATIC,
                List.of(returnClass, classes),
                "java/lang/invoke/MethodType#methodType!(Ljava/lang/Class;[Ljava/lang/Class;)Ljava/lang/invoke/MethodType;"));
        return result;
    }

    private static IrValue classObject(Type type, ValueFactory values, List<IrInstruction> instructions) {
        IrValue result = values.next(IrType.REFERENCE);
        if (type.getSort() == Type.OBJECT || type.getSort() == Type.ARRAY) {
            instructions.add(IrInstruction.symbolicConstant(result, IrOpcode.CONST_CLASS, "class:" + type.getDescriptor()));
        } else {
            String wrapper = switch (type.getSort()) {
                case Type.VOID -> "Void";
                case Type.BOOLEAN -> "Boolean";
                case Type.CHAR -> "Character";
                case Type.BYTE -> "Byte";
                case Type.SHORT -> "Short";
                case Type.INT -> "Integer";
                case Type.LONG -> "Long";
                case Type.FLOAT -> "Float";
                case Type.DOUBLE -> "Double";
                default -> throw new IllegalArgumentException("unexpected primitive " + type);
            };
            instructions.add(IrInstruction.fieldGet(result, IrOpcode.GET_STATIC, List.of(),
                    "java/lang/" + wrapper + "#TYPE!Ljava/lang/Class;"));
        }
        return result;
    }

    private MethodTypeArgumentLowering() {}
}
