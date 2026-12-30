package intrinsic.vector;

public record GemmKernelSpec(
        VectorKernelGenerator.ElementType elemType,
        int[] paramTypeTags,
        int aPtrParam,
        int bPtrParam,
        int cPtrParam,
        int mParam,
        int nParam,
        int kParam,
        int ldaParam,
        int ldbParam,
        int ldcParam,
        boolean accumulate,
        int tileM,
        int tileN,
        int tileK
) {
}
