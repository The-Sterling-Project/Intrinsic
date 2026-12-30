package intrinsic.vector;

public record SlpStorePack(int outPtrParamIndex, long baseByteOffset, int lanes, SlpNode root,
                           int minOrder, int maxOrder) {
    public SlpStorePack(int outPtrParamIndex, long baseByteOffset, int lanes, SlpNode root) {
        this(outPtrParamIndex, baseByteOffset, lanes, root, 0, 0);
    }
}
