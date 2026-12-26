package com.dsh.watchreader

/**
 * 标记需要重复测量、依赖机器环境的性能基准。
 *
 * 默认 JVM 测试任务排除该标记；使用 `-Pperformance` 才执行。功能正确性测试
 * 即使文件名叫 Optimization/Benchmark，也不应加入此标记。
 */
interface PerformanceTest
