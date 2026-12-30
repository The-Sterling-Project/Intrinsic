package intrinsic.vector;

public record SlpKernelSpec(
        VectorKernelGenerator.ElementType elemType,
        int[] paramTypeTags,
        int retTypeTag,
        int lanes,
        SlpStorePack[] stores,
        SlpNode returnNode,
        boolean needsAliasCheck,
        int[] aliasReadPtrParams,
        int[] aliasWritePtrParams
) {
}
