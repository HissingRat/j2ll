package xyz.melodysky.ir.ssa;

import java.util.List;
import java.util.Optional;
import org.objectweb.asm.Type;
import xyz.melodysky.ir.model.IrInstruction;
import xyz.melodysky.ir.model.IrOpcode;
import xyz.melodysky.ir.model.IrType;
import xyz.melodysky.ir.model.IrValue;
import xyz.melodysky.runtime.RuntimeHelperCatalog;
import xyz.melodysky.runtime.RuntimeHelperKind;

/** Uses the JVM invoker for the bytecode call-site type before crossing the boxed JNI bridge. */
final class MethodHandleInvocationLowering {
    private final RuntimeHelperCatalog runtimeHelpers;

    MethodHandleInvocationLowering(RuntimeHelperCatalog runtimeHelpers) {
        this.runtimeHelpers = runtimeHelpers;
    }

    static boolean supports(Type signature) {
        // ASM counts the receiver slot. The invoker itself needs one extra target-handle slot.
        int slotsIncludingReceiver = signature.getArgumentsAndReturnSizes() >> 2;
        return slotsIncludingReceiver <= 254 && MethodTypeArgumentLowering.supportedDescriptor(signature);
    }

    void emit(String invocation, Type signature, List<IrValue> operands, IrType returnType,
            ValueFactory values, StackState stack, List<IrInstruction> instructions) {
        IrValue type = MethodTypeArgumentLowering.emit(signature, values, instructions);
        IrValue invoker = values.next(IrType.REFERENCE);
        String factory = invocation.equals("invokeExact") ? "exactInvoker" : "invoker";
        instructions.add(IrInstruction.call(Optional.of(invoker), IrOpcode.CALL_STATIC, List.of(type),
                "java/lang/invoke/MethodHandles#" + factory + "!(Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;"));
        IrValue bound = values.next(IrType.REFERENCE);
        instructions.add(IrInstruction.call(Optional.of(bound), IrOpcode.CALL_VIRTUAL,
                List.of(invoker, operands.get(0)), "java/lang/invoke/MethodHandle#bindTo!(Ljava/lang/Object;)Ljava/lang/invoke/MethodHandle;"));
        appendMethodHandleInvokeWithArguments(signature.getDescriptor(), bound, operands.subList(1, operands.size()),
                returnType, values, stack, instructions);
    }

    private static String additionalWrapper(Type type) {
        return switch (type.getSort()) {
            case Type.BYTE -> "java/lang/Byte";
            case Type.SHORT -> "java/lang/Short";
            case Type.CHAR -> "java/lang/Character";
            case Type.FLOAT -> "java/lang/Float";
            default -> null;
        };
    }

    private void appendMethodHandleInvokeWithArguments(
            String invokeDescriptor,
            IrValue boundInvoker,
            List<IrValue> arguments,
            IrType returnType,
            ValueFactory values,
            StackState stack,
            List<IrInstruction> instructions) {
        Type[] argumentTypes = Type.getArgumentTypes(invokeDescriptor);
        IrValue count = values.next(IrType.I32);
        instructions.add(IrInstruction.constInt(count, arguments.size()));
        IrValue boxedArguments = values.next(IrType.REFERENCE);
        instructions.add(IrInstruction.operation(
                Optional.of(boxedArguments),
                IrOpcode.NEW_ARRAY,
                List.of(count),
                "referenceArray:java/lang/Object"));
        for (int index = 0; index < arguments.size(); index++) {
            IrValue boxed = boxMethodHandleArgument(arguments.get(index), argumentTypes[index], values, instructions);
            IrValue slot = values.next(IrType.I32);
            instructions.add(IrInstruction.constInt(slot, index));
            instructions.add(IrInstruction.operation(
                    Optional.empty(),
                    IrOpcode.ARRAY_STORE_REF,
                    List.of(boxedArguments, slot, boxed),
                    "reference"));
        }
        IrValue rawResult = returnType == IrType.VOID ? null : values.next(IrType.REFERENCE);
        instructions.add(IrInstruction.call(
                Optional.ofNullable(rawResult),
                IrOpcode.CALL_VIRTUAL,
                List.of(boundInvoker, boxedArguments),
                "java/lang/invoke/MethodHandle#invokeWithArguments!([Ljava/lang/Object;)Ljava/lang/Object;"));
        if (returnType == IrType.VOID) {
            return;
        }
        IrValue finalResult = unboxMethodHandleResult(rawResult, Type.getReturnType(invokeDescriptor), returnType, values, instructions);
        stack.push(finalResult);
    }

    private IrValue boxMethodHandleArgument(
            IrValue argument,
            Type argumentType,
            ValueFactory values,
            List<IrInstruction> instructions) {
        if (argument.type() == IrType.REFERENCE) {
            return argument;
        }
        String wrapper = additionalWrapper(argumentType);
        if (wrapper != null) {
            IrValue converted = values.next(IrType.REFERENCE);
            instructions.add(IrInstruction.call(Optional.of(converted), IrOpcode.CALL_STATIC, List.of(argument),
                    wrapper + "#valueOf!(" + argumentType.getDescriptor() + ")L" + wrapper + ";"));
            return converted;
        }
        RuntimeHelperKind helperKind = switch (argumentType.getSort()) {
            case Type.BOOLEAN -> RuntimeHelperKind.BOOLEAN_VALUE_OF;
            case Type.LONG -> RuntimeHelperKind.LONG_VALUE_OF;
            case Type.DOUBLE -> RuntimeHelperKind.DOUBLE_VALUE_OF;
            default -> RuntimeHelperKind.INTEGER_VALUE_OF;
        };
        IrValue boxed = values.next(IrType.REFERENCE);
        instructions.add(IrInstruction.call(
                Optional.of(boxed),
                IrOpcode.CALL_RUNTIME_HELPER,
                List.of(argument),
                runtimeHelpers.helper(helperKind).orElseThrow().llvmSymbol()));
        return boxed;
    }

    private IrValue unboxMethodHandleResult(
            IrValue rawResult,
            Type resultType,
            IrType returnType,
            ValueFactory values,
            List<IrInstruction> instructions) {
        if (returnType == IrType.REFERENCE) {
            return rawResult;
        }
        String wrapper = additionalWrapper(resultType);
        if (wrapper != null) {
            IrValue converted = values.next(returnType);
            instructions.add(IrInstruction.call(Optional.of(converted), IrOpcode.CALL_VIRTUAL, List.of(rawResult),
                    wrapper + "#" + resultType.getClassName() + "Value!()" + resultType.getDescriptor()));
            return converted;
        }
        RuntimeHelperKind helperKind = switch (resultType.getSort()) {
            case Type.BOOLEAN -> RuntimeHelperKind.BOOLEAN_BOOLEAN_VALUE;
            case Type.LONG -> RuntimeHelperKind.LONG_LONG_VALUE;
            case Type.DOUBLE -> RuntimeHelperKind.DOUBLE_DOUBLE_VALUE;
            default -> RuntimeHelperKind.INTEGER_INT_VALUE;
        };
        IrValue unboxed = values.next(returnType);
        instructions.add(IrInstruction.call(
                Optional.of(unboxed),
                IrOpcode.CALL_RUNTIME_HELPER,
                List.of(rawResult),
                runtimeHelpers.helper(helperKind).orElseThrow().llvmSymbol()));
        return unboxed;
    }
}
