package intrinsic.vector;

public record Stencil2DKernelSpec(
        VectorKernelGenerator.ElementType elemType,
        int[] paramTypeTags,
        int inPtrParamIndex,
        int inStrideParamIndex,
        int outPtrParamIndex,
        int outStrideParamIndex,
        int yStartParam,
        int constYStart,
        int yEndParam,
        int constYEnd,
        int xStartParam,
        int constXStart,
        int xEndParam,
        int constXEnd,
        int[] tapDy,
        int[] tapDx,
        long[] tapWeightBits,
        int[] tapWeightParamIndices
) {
}
