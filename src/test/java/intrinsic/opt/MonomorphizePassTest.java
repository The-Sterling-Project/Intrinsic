package intrinsic.opt;

import intrinsic.Intrinsic;
import intrinsic.annotation.Monomorphize;
import intrinsic.annotation.TypeHint;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class MonomorphizePassTest {

    interface Shape {
        float volume();
    }

    static final class Box implements Shape {
        final float a, b, c;
        Box(float a, float b, float c) { this.a = a; this.b = b; this.c = c; }
        @Override public float volume() { return a * b * c; }
    }

    static final class Sphere implements Shape {
        final float r;
        Sphere(float r) { this.r = r; }
        @Override public float volume() { return 4.0f / 3.0f * 3.1415927f * r * r * r; }
    }

    static final class Cylinder implements Shape {
        final float r, h;
        Cylinder(float r, float h) { this.r = r; this.h = h; }
        @Override public float volume() { return 3.1415927f * r * r * h; }
    }

    static final class Cone implements Shape {
        final float r, h;
        Cone(float r, float h) { this.r = r; this.h = h; }
        @Override public float volume() { return (3.1415927f * r * r * h) / 3.0f; }
    }

    // Unlisted 5th implementation - must hit fallback path.
    static final class Pyramid implements Shape {
        final float base, h;
        Pyramid(float base, float h) { this.base = base; this.h = h; }
        @Override public float volume() { return (base * base * h) / 3.0f; }
    }

    static class Kernel {
        @Monomorphize(maxBranches = 6, forceInlineTargets = true)
        static float computeOne(@TypeHint({Box.class, Sphere.class, Cylinder.class, Cone.class}) Shape s) {
            return s.volume();
        }
    }

    @Test
    void guardedMonomorphizationWorksAndFallsBack() throws Throwable {
        Shape box = new Box(2, 3, 4);          // 24
        Shape sphere = new Sphere(2);          // ~33.510323
        Shape cylinder = new Cylinder(2, 5);   // ~62.831856
        Shape cone = new Cone(2, 3);           // ~12.566371
        Shape pyramid = new Pyramid(3, 6);     // 18

        Intrinsic.optimize(Kernel.class);

        // Interpreter / immediate correctness
        assertEquals(24.0f, Kernel.computeOne(box), 0.001f);
        assertEquals(33.510323f, Kernel.computeOne(sphere), 0.01f);
        assertEquals(62.831856f, Kernel.computeOne(cylinder), 0.01f);
        assertEquals(12.566371f, Kernel.computeOne(cone), 0.01f);
        // Fallback for unlisted type
        assertEquals(18.0f, Kernel.computeOne(pyramid), 0.001f);

        // C2 warmup path
        double sum = 0d;
        for (int i = 0; i < 100_000; i++) {
            sum += Kernel.computeOne(box);
            sum += Kernel.computeOne(sphere);
            sum += Kernel.computeOne(cylinder);
            sum += Kernel.computeOne(cone);
            sum += Kernel.computeOne(pyramid); // fallback must remain correct
        }
        double expectedOne = 24.0d + 33.510323d + 62.831856d + 12.566371d + 18.0d;
        assertEquals(expectedOne * 100_000d, sum, 1.0d);

        // Post-warmup exact checks
        assertEquals(24.0f, Kernel.computeOne(box), 0.001f);
        assertEquals(18.0f, Kernel.computeOne(pyramid), 0.001f);
    }

    interface DefaultShape {
        default int value() {
            return 7;
        }
    }

    static final class DefaultImpl implements DefaultShape {
    }

    static class DefaultKernel {
        @Monomorphize
        static int call(@TypeHint({DefaultImpl.class}) DefaultShape s) {
            return s.value();
        }
    }

    @Test
    void supportsDefaultInterfaceMethod() {
        Intrinsic.optimize(DefaultKernel.class);
        DefaultShape s = new DefaultImpl();
        assertEquals(7, DefaultKernel.call(s));
        int sum = 0;
        for (int i = 0; i < 100_000; i++) {
            sum += DefaultKernel.call(s);
        }
        assertEquals(700_000, sum);
    }

    interface Side {
        int v();
    }

    static final class Left implements Side {
        @Override
        public int v() {
            return 1;
        }
    }

    static final class Right implements Side {
        @Override
        public int v() {
            return 2;
        }
    }

    static class TwoParamKernel {
        @Monomorphize
        static int both(@TypeHint({Left.class}) Side a, @TypeHint({Right.class}) Side b) {
            return a.v() + b.v();
        }
    }

    @Test
    void mergesTypeHintsForSameParameterType() {
        Intrinsic.optimize(TwoParamKernel.class);
        Side left = new Left();
        Side right = new Right();
        assertEquals(3, TwoParamKernel.both(left, right));
        int sum = 0;
        for (int i = 0; i < 100_000; i++) {
            sum += TwoParamKernel.both(left, right);
        }
        assertEquals(300_000, sum);
    }

    interface VoidAction {
        void act();
    }

    static final class NoOpAction implements VoidAction {
        @Override
        public void act() {
        }
    }

    static final class CountingAction implements VoidAction {
        int count;
        @Override
        public void act() {
            count++;
        }
    }

    static class VoidFoldKernel {
        @Monomorphize
        static void run(@TypeHint({NoOpAction.class, CountingAction.class}) VoidAction a) {
            a.act();
        }
    }

    @Test
    void foldsEmptyVoidTarget() {
        Intrinsic.optimize(VoidFoldKernel.class);
        NoOpAction noOp = new NoOpAction();
        CountingAction counting = new CountingAction();
        VoidFoldKernel.run(noOp);
        VoidFoldKernel.run(counting);
        VoidFoldKernel.run(counting);
        assertEquals(2, counting.count);

        for (int i = 0; i < 100_000; i++) {
            VoidFoldKernel.run(noOp);
            VoidFoldKernel.run(counting);
        }
        assertEquals(100_002, counting.count);
    }

    public interface ConstInt {
        int value();
    }

    static final class ConstInt42 implements ConstInt {
        @Override
        public int value() {
            return 42;
        }
    }

    static final class ConstInt7 implements ConstInt {
        @Override
        public int value() {
            return 7;
        }
    }

    interface ConstBool {
        boolean flag();
    }

    static final class TrueFlag implements ConstBool {
        @Override
        public boolean flag() {
            return true;
        }
    }

    static final class FalseFlag implements ConstBool {
        @Override
        public boolean flag() {
            return false;
        }
    }

    interface ConstStr {
        String text();
    }

    static final class HelloStr implements ConstStr {
        @Override
        public String text() {
            return "hello";
        }
    }

    interface ConstRef {
        Object ref();
    }

    static final class NullRef implements ConstRef {
        @Override
        public Object ref() {
            return null;
        }
    }

    static class ConstKernel {
        @Monomorphize
        static int readInt(@TypeHint({ConstInt42.class, ConstInt7.class}) ConstInt c) {
            return c.value();
        }

        @Monomorphize
        static boolean readBool(@TypeHint({TrueFlag.class, FalseFlag.class}) ConstBool c) {
            return c.flag();
        }

        @Monomorphize
        static String readStr(@TypeHint({HelloStr.class}) ConstStr c) {
            return c.text();
        }

        @Monomorphize
        static Object readRef(@TypeHint({NullRef.class}) ConstRef c) {
            return c.ref();
        }
    }

    @Test
    void foldsConstantReturnTargets() {
        Intrinsic.optimize(ConstKernel.class);
        ConstInt c42 = new ConstInt42();
        ConstInt c7 = new ConstInt7();
        assertEquals(42, ConstKernel.readInt(c42));
        assertEquals(7, ConstKernel.readInt(c7));

        ConstBool t = new TrueFlag();
        ConstBool f = new FalseFlag();
        assertTrue(ConstKernel.readBool(t));
        assertFalse(ConstKernel.readBool(f));

        ConstStr s = new HelloStr();
        assertEquals("hello", ConstKernel.readStr(s));

        ConstRef n = new NullRef();
        assertNull(ConstKernel.readRef(n));

        int sum = 0;
        for (int i = 0; i < 100_000; i++) {
            sum += ConstKernel.readInt(c42);
            sum += ConstKernel.readInt(c7);
            sum += ConstKernel.readBool(t) ? 1 : 0;
            sum += ConstKernel.readBool(f) ? 1 : 0;
        }
        assertEquals((42 + 7 + 1) * 100_000, sum);
        assertEquals("hello", ConstKernel.readStr(s));
        assertNull(ConstKernel.readRef(n));
    }

    static final class ExtraInt implements ConstInt {
        @Override
        public int value() {
            return 99;
        }
    }

    @Test
    void unhintedSubclassHitsFallbackSafely() {
        Intrinsic.optimize(ConstKernel.class);
        ConstInt hinted = new ConstInt42();
        ConstInt unhinted = new ExtraInt();
        assertEquals(42, ConstKernel.readInt(hinted));
        assertEquals(99, ConstKernel.readInt(unhinted));

        int sum = 0;
        for (int i = 0; i < 100_000; i++) {
            sum += ConstKernel.readInt(hinted);
            sum += ConstKernel.readInt(unhinted);
        }
        assertEquals((42 + 99) * 100_000, sum);
        // Null receiver must still throw NPE from the guarded getClass() path
        assertThrows(NullPointerException.class, () -> ConstKernel.readInt(null));
    }

    interface Pair {
        int left();
        int right();
    }

    static final class PairA implements Pair {
        @Override public int left() { return 1; }
        @Override public int right() { return 2; }
    }

    static final class PairB implements Pair {
        @Override public int left() { return 10; }
        @Override public int right() { return 20; }
    }

    static final class PairC implements Pair {
        @Override public int left() { return 100; }
        @Override public int right() { return 200; }
    }

    static class FuseKernel {
        @Monomorphize
        static int sumBoth(@TypeHint({PairA.class, PairB.class}) Pair p) {
            int l = p.left();
            int r = p.right();
            return l + r;
        }
    }

    @Test
    void fusesConsecutiveCallsOnSameReceiverLocal() {
        Intrinsic.optimize(FuseKernel.class);
        Pair a = new PairA();
        Pair b = new PairB();
        Pair c = new PairC();
        assertEquals(3, FuseKernel.sumBoth(a));
        assertEquals(30, FuseKernel.sumBoth(b));
        assertEquals(300, FuseKernel.sumBoth(c));

        int sum = 0;
        for (int i = 0; i < 100_000; i++) {
            sum += FuseKernel.sumBoth(a);
            sum += FuseKernel.sumBoth(b);
            sum += FuseKernel.sumBoth(c);
        }
        assertEquals((3 + 30 + 300) * 100_000, sum);
    }

    static class CompoundStackKernel {
        @Monomorphize
        static int sumDirect(@TypeHint({PairA.class, PairB.class}) Pair p) {
            return p.left() + p.right();
        }
    }

    @Test
    void compoundStackExpressionIsNotFusedUnsafely() {
        Intrinsic.optimize(CompoundStackKernel.class);
        Pair a = new PairA();
        Pair b = new PairB();
        Pair c = new PairC();
        assertEquals(3, CompoundStackKernel.sumDirect(a));
        assertEquals(30, CompoundStackKernel.sumDirect(b));
        assertEquals(300, CompoundStackKernel.sumDirect(c));

        int sum = 0;
        for (int i = 0; i < 100_000; i++) {
            sum += CompoundStackKernel.sumDirect(a);
            sum += CompoundStackKernel.sumDirect(b);
            sum += CompoundStackKernel.sumDirect(c);
        }
        assertEquals((3 + 30 + 300) * 100_000, sum);
    }

    static final class ByteArrayClassLoader extends ClassLoader {
        private final java.util.Map<String, byte[]> defs = new java.util.HashMap<>();

        ByteArrayClassLoader(ClassLoader parent) {
            super(parent);
        }

        void define(String name, byte[] bytes) {
            defs.put(name, bytes);
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            byte[] bytes = defs.get(name);
            if (bytes != null) {
                return defineClass(name, bytes, 0, bytes.length);
            }
            throw new ClassNotFoundException(name);
        }

        @Override
        public java.io.InputStream getResourceAsStream(String name) {
            String className = name.replace('/', '.').replace('\\', '.');
            if (className.endsWith(".class")) {
                className = className.substring(0, className.length() - 6);
            }
            byte[] bytes = defs.get(className);
            if (bytes != null) {
                return new java.io.ByteArrayInputStream(bytes);
            }
            return super.getResourceAsStream(name);
        }
    }

    @Test
    void foldsTargetLoadedFromCustomClassLoader() throws Throwable {
        ByteArrayClassLoader loader = new ByteArrayClassLoader(MonomorphizePassTest.class.getClassLoader());

        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of();
        java.lang.constant.ClassDesc constIntDesc = java.lang.constant.ClassDesc.of("intrinsic.opt.MonomorphizePassTest$ConstInt");
        java.lang.constant.ClassDesc dynImplDesc = java.lang.constant.ClassDesc.of("intrinsic.opt.DynConstInt");
        byte[] implBytes = cf.build(dynImplDesc, clb -> {
            clb.withFlags(java.lang.reflect.AccessFlag.PUBLIC, java.lang.reflect.AccessFlag.FINAL);
            clb.withInterfaceSymbols(constIntDesc);
            clb.withMethod("<init>", java.lang.constant.MethodTypeDesc.of(java.lang.constant.ConstantDescs.CD_void), java.lang.classfile.ClassFile.ACC_PUBLIC, mb ->
                mb.withCode(cb -> {
                    cb.aload(0);
                    cb.invokespecial(java.lang.constant.ConstantDescs.CD_Object, "<init>", java.lang.constant.MethodTypeDesc.of(java.lang.constant.ConstantDescs.CD_void));
                    cb.return_();
                }));
            clb.withMethod("value", java.lang.constant.MethodTypeDesc.of(java.lang.constant.ConstantDescs.CD_int), java.lang.classfile.ClassFile.ACC_PUBLIC, mb ->
                mb.withCode(cb -> {
                    cb.ldc(123);
                    cb.ireturn();
                }));
        });
        loader.define("intrinsic.opt.DynConstInt", implBytes);
        Class<?> dynImplClass = loader.loadClass("intrinsic.opt.DynConstInt");
        Object dynImpl = dynImplClass.getDeclaredConstructor().newInstance();

        java.lang.constant.ClassDesc kernelDesc = java.lang.constant.ClassDesc.of("intrinsic.opt.DynKernel");
        java.lang.constant.MethodTypeDesc callDesc = java.lang.constant.MethodTypeDesc.of(java.lang.constant.ConstantDescs.CD_int, constIntDesc);
        byte[] kernelBytes = cf.build(kernelDesc, clb -> {
            clb.withFlags(java.lang.reflect.AccessFlag.PUBLIC, java.lang.reflect.AccessFlag.FINAL);
            clb.withMethod("call", callDesc, java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_STATIC, mb -> {
                mb.with(java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute.of(
                        java.lang.classfile.Annotation.of(java.lang.constant.ClassDesc.of("intrinsic.annotation.Monomorphize")),
                        java.lang.classfile.Annotation.of(
                            java.lang.constant.ClassDesc.of("intrinsic.annotation.TypeHint"),
                            java.lang.classfile.AnnotationElement.of("value",
                                java.lang.classfile.AnnotationValue.ofArray(java.util.List.of(java.lang.classfile.AnnotationValue.ofClass(dynImplDesc))))
                        )
                ));
                mb.withCode(cb -> {
                    cb.aload(0);
                    cb.invokeinterface(constIntDesc, "value", java.lang.constant.MethodTypeDesc.of(java.lang.constant.ConstantDescs.CD_int));
                    cb.ireturn();
                });
            });
        });
        loader.define("intrinsic.opt.DynKernel", kernelBytes);
        Class<?> kernelClass = loader.loadClass("intrinsic.opt.DynKernel");

        Intrinsic.optimize(kernelClass);
        java.lang.reflect.Method call = kernelClass.getDeclaredMethod("call", ConstInt.class);
        assertEquals(123, (int) call.invoke(null, dynImpl));

        ConstInt hinted = new ConstInt42();
        assertEquals(42, (int) call.invoke(null, hinted));

        int sum = 0;
        for (int i = 0; i < 100_000; i++) {
            sum += (int) call.invoke(null, dynImpl);
            sum += (int) call.invoke(null, hinted);
        }
        assertEquals((123 + 42) * 100_000, sum);
    }

    interface Eval {
        int eval(int x);
    }

    static final class AddOne implements Eval {
        @Override
        public int eval(int x) {
            return x + 1;
        }
    }

    static final class AddTen implements Eval {
        @Override
        public int eval(int x) {
            return x + 10;
        }
    }

    static class IncKernel {
        @Monomorphize
        static int sumWithIncrement(@TypeHint({AddOne.class, AddTen.class}) Eval p, int i) {
            int a = p.eval(i);
            i++;
            int b = p.eval(i);
            return a + b;
        }
    }

    @Test
    void doesNotFuseAcrossIincStore() {
        Intrinsic.optimize(IncKernel.class);
        Eval addOne = new AddOne();
        Eval addTen = new AddTen();
        // i = 5: a = 6, i becomes 6, b = 7, sum = 13
        assertEquals(13, IncKernel.sumWithIncrement(addOne, 5));
        // i = 5: a = 15, i becomes 6, b = 16, sum = 31
        assertEquals(31, IncKernel.sumWithIncrement(addTen, 5));

        int sum = 0;
        for (int n = 0; n < 10_000; n++) {
            sum += IncKernel.sumWithIncrement(addOne, n);
            sum += IncKernel.sumWithIncrement(addTen, n);
        }
        int expected = 0;
        for (int n = 0; n < 10_000; n++) {
            expected += (n + 1) + (n + 2);
            expected += (n + 10) + (n + 11);
        }
        assertEquals(expected, sum);
    }

    interface SyncConst {
        int value();
    }

    static final class SyncConstImpl implements SyncConst {
        @Override
        public synchronized int value() {
            return 77;
        }
    }

    static final class PlainConstImpl implements SyncConst {
        @Override
        public int value() {
            return 77;
        }
    }

    static class SyncKernel {
        @Monomorphize
        static int read(@TypeHint({SyncConstImpl.class, PlainConstImpl.class}) SyncConst c) {
            return c.value();
        }
    }

    @Test
    void doesNotFoldSynchronizedTarget() {
        Intrinsic.optimize(SyncKernel.class);
        SyncConst sync = new SyncConstImpl();
        SyncConst plain = new PlainConstImpl();
        assertEquals(77, SyncKernel.read(sync));
        assertEquals(77, SyncKernel.read(plain));

        int sum = 0;
        for (int i = 0; i < 100_000; i++) {
            sum += SyncKernel.read(sync);
            sum += SyncKernel.read(plain);
        }
        assertEquals(77 * 2 * 100_000, sum);
    }

    @Test
    void rejectsCrossPackageProtectedSiblingTarget() throws Throwable {
        ByteArrayClassLoader loader = new ByteArrayClassLoader(MonomorphizePassTest.class.getClassLoader());
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of();

        java.lang.constant.ClassDesc baseDesc = java.lang.constant.ClassDesc.of("p1.ProtBase");
        byte[] baseBytes = cf.build(baseDesc, clb -> {
            clb.withFlags(java.lang.reflect.AccessFlag.PUBLIC);
            clb.withMethod("<init>", java.lang.constant.MethodTypeDesc.of(java.lang.constant.ConstantDescs.CD_void), java.lang.classfile.ClassFile.ACC_PUBLIC, mb ->
                mb.withCode(cb -> {
                    cb.aload(0);
                    cb.invokespecial(java.lang.constant.ConstantDescs.CD_Object, "<init>", java.lang.constant.MethodTypeDesc.of(java.lang.constant.ConstantDescs.CD_void));
                    cb.return_();
                }));
            clb.withMethod("v", java.lang.constant.MethodTypeDesc.of(java.lang.constant.ConstantDescs.CD_int), java.lang.classfile.ClassFile.ACC_PROTECTED, mb ->
                mb.withCode(cb -> {
                    cb.iconst_1();
                    cb.ireturn();
                }));
        });
        loader.define("p1.ProtBase", baseBytes);
        Class<?> baseClass = loader.loadClass("p1.ProtBase");

        java.lang.constant.ClassDesc siblingDesc = java.lang.constant.ClassDesc.of("p2.ProtSibling");
        byte[] siblingBytes = cf.build(siblingDesc, clb -> {
            clb.withFlags(java.lang.reflect.AccessFlag.PUBLIC);
            clb.withSuperclass(baseDesc);
            clb.withMethod("<init>", java.lang.constant.MethodTypeDesc.of(java.lang.constant.ConstantDescs.CD_void), java.lang.classfile.ClassFile.ACC_PUBLIC, mb ->
                mb.withCode(cb -> {
                    cb.aload(0);
                    cb.invokespecial(baseDesc, "<init>", java.lang.constant.MethodTypeDesc.of(java.lang.constant.ConstantDescs.CD_void));
                    cb.return_();
                }));
            clb.withMethod("v", java.lang.constant.MethodTypeDesc.of(java.lang.constant.ConstantDescs.CD_int), java.lang.classfile.ClassFile.ACC_PROTECTED, mb ->
                mb.withCode(cb -> {
                    cb.iconst_2();
                    cb.ireturn();
                }));
        });
        loader.define("p2.ProtSibling", siblingBytes);
        Class<?> siblingClass = loader.loadClass("p2.ProtSibling");

        // Owner is in same package as base (so protected access to base.v() is legal), but target impl is in p2.
        java.lang.constant.ClassDesc ownerDesc = java.lang.constant.ClassDesc.of("p1.ProtOwner");
        java.lang.constant.MethodTypeDesc callDesc = java.lang.constant.MethodTypeDesc.of(java.lang.constant.ConstantDescs.CD_int, baseDesc);
        byte[] ownerBytes = cf.build(ownerDesc, clb -> {
            clb.withFlags(java.lang.reflect.AccessFlag.PUBLIC);
            clb.withSuperclass(baseDesc);
            clb.withMethod("<init>", java.lang.constant.MethodTypeDesc.of(java.lang.constant.ConstantDescs.CD_void), java.lang.classfile.ClassFile.ACC_PUBLIC, mb ->
                mb.withCode(cb -> {
                    cb.aload(0);
                    cb.invokespecial(baseDesc, "<init>", java.lang.constant.MethodTypeDesc.of(java.lang.constant.ConstantDescs.CD_void));
                    cb.return_();
                }));
            clb.withMethod("call", callDesc, java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_STATIC, mb -> {
                mb.with(java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute.of(
                    java.lang.classfile.Annotation.of(java.lang.constant.ClassDesc.of("intrinsic.annotation.Monomorphize")),
                    java.lang.classfile.Annotation.of(
                        java.lang.constant.ClassDesc.of("intrinsic.annotation.TypeHint"),
                        java.lang.classfile.AnnotationElement.of("value",
                            java.lang.classfile.AnnotationValue.ofArray(java.util.List.of(java.lang.classfile.AnnotationValue.ofClass(siblingDesc))))
                    )
                ));
                mb.withCode(cb -> {
                    cb.aload(0);
                    cb.invokevirtual(baseDesc, "v", java.lang.constant.MethodTypeDesc.of(java.lang.constant.ConstantDescs.CD_int));
                    cb.ireturn();
                });
            });
        });
        loader.define("p1.ProtOwner", ownerBytes);
        Class<?> ownerClass = loader.loadClass("p1.ProtOwner");

        Object sibling = siblingClass.getDeclaredConstructor().newInstance();
        java.lang.reflect.Method call = ownerClass.getDeclaredMethod("call", baseClass);

        assertEquals(2, (int) call.invoke(null, sibling));
        Intrinsic.optimize(ownerClass);
        assertEquals(2, (int) call.invoke(null, sibling));
    }

    static class ArrayHintKernel {
        @Monomorphize
        static String str(@TypeHint({String[].class}) Object obj) {
            return obj.toString();
        }
    }

    @Test
    void rejectsArrayTargetClassWithoutCrashing() {
        assertDoesNotThrow(() -> Intrinsic.optimize(ArrayHintKernel.class));
        assertEquals("abc", ArrayHintKernel.str("abc"));
    }

    interface DualOp {
        int foo(int x);
        int bar(int x);
    }

    public static final class DualImplA implements DualOp {
        @Override public int foo(int x) { return x + 10; }
        @Override public int bar(int x) { return x * 2; }
    }

    public static final class DualImplB implements DualOp {
        @Override public int foo(int x) { return x + 20; }
        @Override public int bar(int x) { return x * 3; }
    }

    static class CallsFallbackKernel {
        @Monomorphize
        @intrinsic.annotation.Calls(owner = DualOp.class, method = "foo", targets = {DualImplA.class})
        static int run(@TypeHint({DualImplA.class, DualImplB.class}) DualOp op, int x) {
            return op.foo(x) + op.bar(x);
        }
    }

    @Test
    void methodSpecificCallsDoesNotSuppressTypeHintOnOtherMethods() throws Exception {
        byte[] original = MonomorphizePassTest.class.getResourceAsStream(
                "/intrinsic/opt/MonomorphizePassTest$CallsFallbackKernel.class").readAllBytes();
        java.lang.reflect.Method runMethod = CallsFallbackKernel.class.getDeclaredMethod("run", DualOp.class, int.class);
        byte[] transformed = new intrinsic.opt.pass.MonomorphizePass()
                .transform(CallsFallbackKernel.class, original, runMethod)
                .orElseThrow(() -> new AssertionError("Expected MonomorphizePass to transform CallsFallbackKernel.run"));
        // Verify bar() was also guarded via @TypeHint (LDC DualImplB.class appears in guard)
        java.lang.classfile.ClassModel model = java.lang.classfile.ClassFile.of().parse(transformed);
        boolean sawDualImplBGuard = false;
        for (java.lang.classfile.MethodModel mm : model.methods()) {
            if (!mm.methodName().equalsString("run")) continue;
            for (java.lang.classfile.CodeElement ce : mm.code().orElseThrow()) {
                if (ce instanceof java.lang.classfile.instruction.ConstantInstruction ci
                        && ci.constantValue() instanceof java.lang.constant.ClassDesc cd
                        && cd.displayName().endsWith("DualImplB")) {
                    sawDualImplBGuard = true;
                }
            }
        }
        assertTrue(sawDualImplBGuard,
                "@Calls on foo() must not suppress @TypeHint monomorphization of bar()");

        Intrinsic.optimize(CallsFallbackKernel.class);
        assertEquals(15 + 10, CallsFallbackKernel.run(new DualImplA(), 5));
        assertEquals(25 + 15, CallsFallbackKernel.run(new DualImplB(), 5));
    }
}
