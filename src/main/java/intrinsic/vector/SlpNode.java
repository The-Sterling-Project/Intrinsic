package intrinsic.vector;

public final class SlpNode {
    public static final int KIND_LOAD_CONTIG = 0;
    public static final int KIND_BROADCAST_CONST = 1;
    public static final int KIND_BROADCAST_PARAM = 2;
    public static final int KIND_GATHER_CONST = 3;
    public static final int KIND_UNARY = 4;
    public static final int KIND_BINARY = 5;
    public static final int KIND_FMA = 6;
    public static final int KIND_CMP = 7;
    public static final int KIND_SELECT = 8;
    public static final int KIND_REDUCE = 9;
    public static final int KIND_PACK_SCALARS = 10;

    public final int kind;
    public final int lanes;
    public int op;
    public int predTag;
    public int ptrParamIndex = -1;
    public long baseByteOffset;
    public int scalarParamIndex = -1;
    public long constBits;
    public int[] gatherPtrParams;
    public long[] gatherByteOffsets;
    public SlpNode a;
    public SlpNode b;
    public SlpNode c;
    public SlpNode[] laneNodes;

    private SlpNode(int kind, int lanes) {
        this.kind = kind;
        this.lanes = lanes;
    }

    public static SlpNode loadContig(int lanes, int ptrParamIndex, long baseByteOffset) {
        SlpNode n = new SlpNode(KIND_LOAD_CONTIG, lanes);
        n.ptrParamIndex = ptrParamIndex;
        n.baseByteOffset = baseByteOffset;
        return n;
    }

    public static SlpNode broadcastConst(int lanes, long constBits) {
        SlpNode n = new SlpNode(KIND_BROADCAST_CONST, lanes);
        n.constBits = constBits;
        return n;
    }

    public static SlpNode broadcastParam(int lanes, int scalarParamIndex) {
        SlpNode n = new SlpNode(KIND_BROADCAST_PARAM, lanes);
        n.scalarParamIndex = scalarParamIndex;
        return n;
    }

    public static SlpNode gatherConst(int lanes, int[] ptrParams, long[] byteOffsets) {
        SlpNode n = new SlpNode(KIND_GATHER_CONST, lanes);
        n.gatherPtrParams = ptrParams;
        n.gatherByteOffsets = byteOffsets;
        return n;
    }

    public static SlpNode unary(int lanes, int op, SlpNode a) {
        SlpNode n = new SlpNode(KIND_UNARY, lanes);
        n.op = op;
        n.a = a;
        return n;
    }

    public static SlpNode binary(int lanes, int op, SlpNode a, SlpNode b) {
        SlpNode n = new SlpNode(KIND_BINARY, lanes);
        n.op = op;
        n.a = a;
        n.b = b;
        return n;
    }

    public static SlpNode fma(int lanes, SlpNode a, SlpNode b, SlpNode c) {
        SlpNode n = new SlpNode(KIND_FMA, lanes);
        n.op = VectorKernelGenerator.EXPR_FMA;
        n.a = a;
        n.b = b;
        n.c = c;
        return n;
    }

    public static SlpNode cmp(int lanes, int predTag, SlpNode a, SlpNode b) {
        SlpNode n = new SlpNode(KIND_CMP, lanes);
        n.predTag = predTag;
        n.a = a;
        n.b = b;
        return n;
    }

    public static SlpNode select(int lanes, SlpNode cond, SlpNode trueNode, SlpNode falseNode) {
        SlpNode n = new SlpNode(KIND_SELECT, lanes);
        n.a = cond;
        n.b = trueNode;
        n.c = falseNode;
        return n;
    }

    public static SlpNode reduce(int lanes, int reduceOp, SlpNode a) {
        SlpNode n = new SlpNode(KIND_REDUCE, lanes);
        n.op = reduceOp;
        n.a = a;
        return n;
    }

    public static SlpNode packScalars(int lanes, SlpNode[] laneNodes) {
        SlpNode n = new SlpNode(KIND_PACK_SCALARS, lanes);
        n.laneNodes = laneNodes;
        return n;
    }

    public boolean producesScalar() {
        return kind == KIND_REDUCE;
    }

    public boolean producesMask() {
        return kind == KIND_CMP;
    }
}
