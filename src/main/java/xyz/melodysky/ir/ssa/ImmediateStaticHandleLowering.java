package xyz.melodysky.ir.ssa;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import xyz.melodysky.frontend.classfile.ParsedMethod;
import xyz.melodysky.frontend.classfile.ParsedProgram;
import xyz.melodysky.ir.model.IrInstruction;
import xyz.melodysky.ir.model.IrOpcode;
import xyz.melodysky.ir.model.IrType;
import xyz.melodysky.ir.model.IrValue;

/** Resolves a nonescaping same-class static handle before its immediate, descriptor-exact call. */
final class ImmediateStaticHandleLowering {
    private final Set<String> declaredStaticMethods;

    ImmediateStaticHandleLowering(ParsedProgram program) {
        declaredStaticMethods = program.classes().stream().filter(owner -> !owner.accessFlags().isInterface())
                .flatMap(owner -> owner.methods().stream())
                .filter(method -> method.accessFlags().isStatic() && method.hasCode())
                .map(ParsedMethod::methodKey).collect(Collectors.toUnmodifiableSet());
    }

    Optional<Handle> target(String caller, AbstractInsnNode insn) {
        if (!(insn instanceof LdcInsnNode ldc) || !(ldc.cst instanceof Handle handle)
                || handle.getTag() != Opcodes.H_INVOKESTATIC || handle.isInterface()
                || !caller.equals(handle.getOwner()) || handle.getName().startsWith("<")
                || !handle.getDesc().startsWith("()")
                || !MethodTypeArgumentLowering.supportedType(Type.getReturnType(handle.getDesc()))
                || !(ldc.getNext() instanceof MethodInsnNode call) || call.getOpcode() != Opcodes.INVOKEVIRTUAL
                || !call.owner.equals("java/lang/invoke/MethodHandle") || !call.name.equals("invokeExact")
                || !call.desc.equals(handle.getDesc())
                || !declaredStaticMethods.contains(caller + "#" + handle.getName() + "!" + handle.getDesc())) {
            return Optional.empty();
        }
        return Optional.of(handle);
    }

    static IrValue resolve(Handle handle, ValueFactory values, List<IrInstruction> instructions) {
        IrValue lookup = values.next(IrType.REFERENCE);
        instructions.add(IrInstruction.call(Optional.of(lookup), IrOpcode.CALL_STATIC, List.of(),
                "java/lang/invoke/MethodHandles#lookup!()Ljava/lang/invoke/MethodHandles$Lookup;"));
        IrValue owner = values.next(IrType.REFERENCE);
        instructions.add(IrInstruction.symbolicConstant(owner, IrOpcode.CONST_CLASS, "class:L" + handle.getOwner() + ";"));
        IrValue name = values.next(IrType.REFERENCE);
        instructions.add(IrInstruction.symbolicConstant(name, IrOpcode.CONST_STRING, "string:" + handle.getName()));
        IrValue type = MethodTypeArgumentLowering.emit(Type.getMethodType(handle.getDesc()), values, instructions);
        IrValue result = values.next(IrType.REFERENCE);
        instructions.add(IrInstruction.call(Optional.of(result), IrOpcode.CALL_VIRTUAL, List.of(lookup, owner, name, type),
                "java/lang/invoke/MethodHandles$Lookup#findStatic!(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;"));
        return result;
    }
}
