# 闪卡异画映射回归

用 JDK 17 编译 `src/MasterTable.java` 及其依赖，再以同一 classpath 编译并运行 `com.atelier.android.PremiumMappings <master.bytes>`。主表来自本机，不随测试分发。

遍历主表中全部异画，固定回归莉迪耶尔、拉拉安瑟姆和黑暗次元等 6 组特殊配对。国服默认严格检查。旧版国际服样本如缺少这些卡，可在主表路径后加 `--available`。只有配对两侧都未收录时才跳过，缺少一侧仍会报错。输出会列出实际覆盖的配对数。

MaterialRuntimeProbe.java 用解密后的生成材质包验证 Unity 实际加载所需的目录顺序和特效像素完整性，防止独立解析成功却在游戏中丢失贴图的回归。

## Windows 自定义闪卡导入安卓

在 Windows 中用莉迪耶尔叠加荧光和扰动，给其中一层应用手绘蒙版，导出安卓模组。用 `CustomFoilDeviceTest.java` 和 `MaterialRuntimeProbe.java` 生成测试 DEX，在测试进程中加载对应版本的安卓 APK，运行 `com.atelier.android.CustomFoilDeviceTest <独立测试目录>`。

测试目录需要导出的 `foil.zip`、测试 APK 配套的 `bundle.bin`、`resources.tsv` 以及按哈希命名的安卓资源副本。每行用制表符分隔资源名、哈希、seed 和依赖。样本需覆盖主图、目标闪卡材质、公共材质、配方用到的纹理及相关依赖。测试重建材质并逐字比对读回的配方，核对 PathID 顺序、纹理引用和内嵌像素。所有临时材质都在测试目录生成并清理。

## 安卓闪卡着色器读取

用 JDK 17 将 `NativeFoilSourceTest.java` 与 `src/NativeFoil.java` 及其依赖编译到同一目录，运行 `com.atelier.android.NativeFoilSourceTest`。测试自行构造四种字节对齐情况，检查着色器正文不会带入下一字段，同时验证损坏或截断的长度会被拒绝。无需游戏文件或安卓设备。

## 官服与 B 服目录回归

`GameDirectoriesTest.java` 可与 `src/GameDirectories.java` 使用 JDK 17 直接编译运行。覆盖官服、B 服和国际服的根目录、路径末尾分隔符、索引和 dat 读写范围、相似包名、相对路径和跨服目录隔离。无需游戏数据，不写游戏文件。

## 主界面依赖与内嵌语音回归

`HomeRegression.java` 使用本机私有样本目录，目录内 resources.tsv 每行是逻辑资源名、哈希、seed、依赖（tab 分隔），文件按哈希命名，另以第二个参数指定包体密钥文件；不随源码发布游戏样本。验证 1005→107541102/900005 的单 CAB 合并、内嵌与外置四条语音事件双向替换字节一致。可用 `-Xmx256m` 检查低堆内存；输出使用 UnityPy 独立核对所有本地引用、贴图像素流、PathID 排序及音频银行。
