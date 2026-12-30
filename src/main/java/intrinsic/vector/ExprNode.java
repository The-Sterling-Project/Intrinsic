package intrinsic.vector;

public final class ExprNode {
    public static final int CMP_EQ = 0;
    public static final int CMP_GT = 1;
    public static final int CMP_LT = 3;
    public static final int CMP_NE = 4;
    public static final int CMP_LE = 5;
    public static final int CMP_GE = 7;
    public static final int CMP_UGT = 17;
    public static final int CMP_ULT = 19;
    public static final int CMP_ULE = 21;
    public static final int CMP_UGE = 23;

    public static final int STRIDE_UNIT = 0;
    public static final int STRIDE_AFFINE = 1;
    public static final int STRIDE_GATHER = 2;

    public int op;
    public int predTag;
    public ExprNode a;
    public ExprNode b;
    public ExprNode c;
    public int inputIndex = -1;
    public int scalarSlotIndex = -1;
    public long constBits;
    public boolean isConst;
    public boolean isLoad;
    public boolean isScalar;
    public boolean isCmp;
    public boolean isSelect;
    public int strideKind;
    public int constStride = 1;
    public int strideParamIndex = -1;
    public int constOffset;
    public int indexInputIndex = -1;

    public static ExprNode load(int inputIndex) {
        ExprNode n = new ExprNode();
        n.isLoad = true;
        n.inputIndex = inputIndex;
        return n;
    }

    public static ExprNode loadStrided(int inputIndex, int constStride, int strideParamIndex, int constOffset) {
        ExprNode n = new ExprNode();
        n.isLoad = true;
        n.inputIndex = inputIndex;
        n.strideKind = STRIDE_AFFINE;
        n.constStride = constStride;
        n.strideParamIndex = strideParamIndex;
        n.constOffset = constOffset;
        return n;
    }

    public static ExprNode gather(int tableInputIndex, int indexInputIndex) {
        ExprNode n = new ExprNode();
        n.isLoad = true;
        n.inputIndex = tableInputIndex;
        n.strideKind = STRIDE_GATHER;
        n.indexInputIndex = indexInputIndex;
        return n;
    }

    public static ExprNode scalar(int scalarSlotIndex) {
        ExprNode n = new ExprNode();
        n.isScalar = true;
        n.scalarSlotIndex = scalarSlotIndex;
        return n;
    }

    public static ExprNode constant(long bits) {
        ExprNode n = new ExprNode();
        n.isConst = true;
        n.constBits = bits;
        return n;
    }

    public static ExprNode unary(int op, ExprNode a) {
        ExprNode n = new ExprNode();
        n.op = op;
        n.a = a;
        return n;
    }

    public static ExprNode binary(int op, ExprNode a, ExprNode b) {
        ExprNode n = new ExprNode();
        n.op = op;
        n.a = a;
        n.b = b;
        return n;
    }

    public static ExprNode fma(ExprNode a, ExprNode b, ExprNode c) {
        ExprNode n = new ExprNode();
        n.op = VectorKernelGenerator.EXPR_FMA;
        n.a = a;
        n.b = b;
        n.c = c;
        return n;
    }

    public static ExprNode cmp(int predTag, ExprNode a, ExprNode b) {
        ExprNode n = new ExprNode();
        n.isCmp = true;
        n.predTag = predTag;
        n.a = a;
        n.b = b;
        return n;
    }

    public static ExprNode select(ExprNode cond, ExprNode trueExpr, ExprNode falseExpr) {
        ExprNode n = new ExprNode();
        n.isSelect = true;
        n.a = cond;
        n.b = trueExpr;
        n.c = falseExpr;
        return n;
    }
}
