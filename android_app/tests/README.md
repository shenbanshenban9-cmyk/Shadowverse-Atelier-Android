# 闪卡异画映射回归

用 JDK 17 编译 `src/MasterTable.java` 及其依赖，再以同一 classpath 编译并运行 `com.atelier.android.PremiumMappings <master.bytes>`。主表来自本机，不随测试分发。

遍历主表中全部异画，固定回归莉迪耶尔、拉拉安瑟姆和黑暗次元等 6 组特殊配对。国服默认严格检查。旧版国际服样本如缺少这些卡，可在主表路径后加 `--available`。只有配对两侧都未收录时才跳过，缺少一侧仍会报错。输出会列出实际覆盖的配对数。

MaterialRuntimeProbe.java 用解密后的生成材质包验证 Unity 实际加载所需的目录顺序和特效像素完整性，防止独立解析成功却在游戏中丢失贴图的回归。

## 创意工坊无损 WebP 选装

`run_jvm.py` 包含 `WorkshopWebpTest`。回环服务会分别返回旧包和混合选装包，测试两端来源的还原、整包校验、下载回执、取消及一次性回退。JVM 使用合成的已知像素模拟 WebP 解码，使用 Java ImageIO 真实写入和读回 PNG。

需要检查设备的系统编解码器时，将 `WorkshopWebpDeviceTest.java` 和测试构建的 `WorkshopWebp`、`WorkshopHttp`、`WorkshopSession`、`FoilRecipe` 及其内部类打入独立测试 DEX。用 `app_process` 运行 `com.atelier.android.WorkshopWebpDeviceTest`，传入独立可写临时目录。测试内置 2×2 的 VP8L 样本，校验透明、半透明和不透明像素在两次解码后的 RGBA 摘要。无需安装应用或访问游戏文件。完成后移除测试 DEX 和临时目录。

## 创意工坊投稿压缩

`run_jvm.py` 中的 `WorkshopUploadTest` 使用回环服务覆盖原包回退、能力协商、新投稿和更新、图像之外的资源、附加元数据、透明像素 RGB 校验、系统生成的 VP8X 包装、无效格式及内存不足。它用已知的合成图和 WebP 字节模拟设备编解码器。

真机测试用 `WorkshopUploadDeviceTest.java` 和测试构建的 `WorkshopUpload`、`WorkshopWebp`、`WorkshopHttp`、`WorkshopSession` 及其内部类生成独立测试 DEX。在新建的临时目录内以 `app_process` 运行 `com.atelier.android.WorkshopUploadDeviceTest`，每个参数都是临时目录里的一个安卓原始投稿包路径。测试按包输出原始量、传输量、成功转换的图数与耗时。成功优化的样本生成后缀为 `.wire.zip` 的相邻文件，原包保留。将结果带回本机与服务端离线还原及图片摘要对照。测试不访问网络、应用数据和游戏目录，结束后移除本次专用样本、结果和测试 DEX。

## Windows 自定义闪卡导入安卓

在 Windows 中用莉迪耶尔叠加荧光和扰动，给其中一层应用手绘蒙版，导出安卓模组。用 `CustomFoilDeviceTest.java` 和 `MaterialRuntimeProbe.java` 生成测试 DEX，在测试进程中加载对应版本的安卓 APK，运行 `com.atelier.android.CustomFoilDeviceTest <独立测试目录>`。

测试目录需要导出的 `foil.zip`、测试 APK 配套的 `bundle.bin`、`resources.tsv` 以及按哈希命名的安卓资源副本。每行用制表符分隔资源名、哈希、seed 和依赖。样本需覆盖主图、目标闪卡材质、公共材质、配方用到的纹理及相关依赖。测试重建材质并逐字比对读回的配方，核对 PathID 顺序、纹理引用和内嵌像素。所有临时材质都在测试目录生成并清理。

## 安卓闪卡着色器读取

用 JDK 17 将 `NativeFoilSourceTest.java` 与 `src/NativeFoil.java` 及其依赖编译到同一目录，运行 `com.atelier.android.NativeFoilSourceTest`。测试自行构造四种字节对齐情况，检查着色器正文不会带入下一字段，同时验证损坏或截断的长度会被拒绝。无需游戏文件或安卓设备。

## 官服与 B 服目录回归

`GameDirectoriesTest.java` 可与 `src/GameDirectories.java` 使用 JDK 17 直接编译运行。覆盖官服、B 服和国际服的根目录、路径末尾分隔符、索引和 dat 读写范围、相似包名、相对路径和跨服目录隔离。无需游戏数据，不写游戏文件。

## 批量导入和回滚压力测试

正式渠道构建后，`run_jvm.py` 会在 64 MiB Java 堆内运行 `ModBatchStressTest`，每次写入 512 个合成模组，每个 4 KiB。测试在最后一个文件读取失败时检查旧索引和原有文件，另行检查共享备份、64 项启停冲突和游戏资源索引变化。写入事务使用独立的模拟游戏目录，故意在最后一个文件提交前修改其内容，校验前 95 个文件完整回滚、外部修改保留，以及重新写入成功。

单独运行该测试时，使用与 `run_jvm.py` 相同的 JDK 17 和类路径，将空的测试目录作为第一个参数，增加 JVM 参数 `-Xmx32m -Datelier.stress.extended=true` 即可扩展至 2,048 个模组。传入目录需位于 `.work` 下。输出中的耗时只计入首次写入模组文件及索引，完整导入的内存与耗时需另在安卓设备测量。

## 主界面依赖与内嵌语音回归

`HomeRegression.java` 使用本机私有样本目录，目录内 resources.tsv 每行是逻辑资源名、哈希、seed、依赖（tab 分隔），文件按哈希命名，另以第二个参数指定包体密钥文件；不随源码发布游戏样本。验证 1005→107541102/900005 的单 CAB 合并、内嵌与外置四条语音事件双向替换字节一致。可用 `-Xmx256m` 检查低堆内存；输出使用 UnityPy 独立核对所有本地引用、贴图像素流、PathID 排序及音频银行。
