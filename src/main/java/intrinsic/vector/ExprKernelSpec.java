package intrinsic.vector;

public record ExprKernelSpec(VectorKernelGenerator.ElementType elemType, int[] paramTypeTags,
                             int[] inputPtrParamIndices, ScalarBinding[] scalars, ExprNode root, int outPtrParamIndex,
                             int lenParamIndex, int recommendedUnroll, int opsPerElem, int bytesMovedPerElem,
                             int liveInputVecs, int liveConstVecs,
                             int outStrideKind, int outConstStride, int outStrideParamIndex, int outConstOffset,
                             int reductionKind, String[] paramHeapArrayDescs) {
    public ExprKernelSpec(VectorKernelGenerator.ElementType elemType, int[] paramTypeTags,
                          int[] inputPtrParamIndices, ScalarBinding[] scalars, ExprNode root, int outPtrParamIndex,
                          int lenParamIndex, int recommendedUnroll, int opsPerElem, int bytesMovedPerElem,
                          int liveInputVecs, int liveConstVecs,
                          int outStrideKind, int outConstStride, int outStrideParamIndex, int outConstOffset,
                          int reductionKind) {
        this(elemType, paramTypeTags, inputPtrParamIndices, scalars, root, outPtrParamIndex,
                lenParamIndex, recommendedUnroll, opsPerElem, bytesMovedPerElem, liveInputVecs, liveConstVecs,
                outStrideKind, outConstStride, outStrideParamIndex, outConstOffset,
                reductionKind, null);
    }

    public ExprKernelSpec(VectorKernelGenerator.ElementType elemType, int[] paramTypeTags,
                          int[] inputPtrParamIndices, ScalarBinding[] scalars, ExprNode root, int outPtrParamIndex,
                          int lenParamIndex, int recommendedUnroll, int opsPerElem, int bytesMovedPerElem,
                          int liveInputVecs, int liveConstVecs,
                          int outStrideKind, int outConstStride, int outStrideParamIndex, int outConstOffset) {
        this(elemType, paramTypeTags, inputPtrParamIndices, scalars, root, outPtrParamIndex,
                lenParamIndex, recommendedUnroll, opsPerElem, bytesMovedPerElem, liveInputVecs, liveConstVecs,
                outStrideKind, outConstStride, outStrideParamIndex, outConstOffset,
                VectorKernelGenerator.REDUCE_NONE, null);
    }

    public ExprKernelSpec(VectorKernelGenerator.ElementType elemType, int[] paramTypeTags,
                          int[] inputPtrParamIndices, ScalarBinding[] scalars, ExprNode root, int outPtrParamIndex,
                          int lenParamIndex, int recommendedUnroll, int opsPerElem, int bytesMovedPerElem,
                          int liveInputVecs, int liveConstVecs) {
        this(elemType, paramTypeTags, inputPtrParamIndices, scalars, root, outPtrParamIndex,
                lenParamIndex, recommendedUnroll, opsPerElem, bytesMovedPerElem, liveInputVecs, liveConstVecs,
                ExprNode.STRIDE_UNIT, 1, -1, 0, VectorKernelGenerator.REDUCE_NONE, null);
    }

    public boolean isReduction() {
        return reductionKind != VectorKernelGenerator.REDUCE_NONE;
    }

    public boolean isHeapArrayParam(int index) {
        return paramHeapArrayDescs != null && index >= 0 && index < paramHeapArrayDescs.length && paramHeapArrayDescs[index] != null;
    }

    public String heapArrayDesc(int index) {
        return paramHeapArrayDescs == null || index < 0 || index >= paramHeapArrayDescs.length ? null : paramHeapArrayDescs[index];
    }
}
