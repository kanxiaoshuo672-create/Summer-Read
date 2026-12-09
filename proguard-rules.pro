# Summer Read · 夏阅 R8 规则
#
# 界面全部在代码里创建，没有反射、没有按类名实例化的 View，
# 因此除行号信息外不需要额外 -keep。

# 保留行号，崩溃堆栈还能定位到源码行（R8 默认已保留 SourceFile）。
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# 依赖（Material、AndroidX、协程、ZXing）自带 consumer rules，会随 AAR 自动合并。
