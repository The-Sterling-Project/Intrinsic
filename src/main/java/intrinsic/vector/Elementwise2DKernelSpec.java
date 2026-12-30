package intrinsic.vector;

public record Elementwise2DKernelSpec(
        VectorKernelGenerator.ElementType elemType,
        int[] paramTypeTags,
        int[] inputPtrParamIndices,
        int[] inputLdParamIndices,
        ScalarBinding[] scalars,
        ExprNode root,
        int outPtrParamIndex,
        int outLdParamIndex,
        int rowsParamIndex,
        int colsParamIndex
) {
}
