# ModelX — 端侧私有 AI 助手（Android）

GGUF 大模型完全在手机本地推理的 Android 应用：离线可用，无账号、无云端、无任何数据上报。

## 功能（v1.0）

| 模块 | 实现 |
| --- | --- |
| 聊天 | 流式输出、tok/s 实时指标、停止、消息长按（复制/编辑重生成/重新生成）、Markdown 渲染（Markwon，流式期间纯文本、完成后渲染）、推理时屏幕常亮 |
| 会话 | 多会话：☰ 列表（时间+消息数）、点按切换、长按重命名/删除、标题搜索；按最近更新排序 |
| 上下文 | 每轮显示 `上下文 已用/总量`（>85% 变红）；超出窗口时引擎自动丢弃最早轮次（保留系统提示与当前输入）并提示丢弃数 |
| 崩溃恢复 | 启动恢复上次会话；流式期间每 2s 落盘；清理崩溃残留的空回复；可选自动重载上次模型（设置开关） |
| 模型 | 9 个精选预设（SmolLM2/Qwen2.5/Llama3.2/Gemma2/Phi3.5）；HF 在线搜索 GGUF → 选量化下载；断点续传；删除；一键加载/卸载 |
| 伙伴 | Pals 人设系统：助手/角色扮演两类，系统提示词 + 人设细节，当前人设切换 |
| 跑分 | prompt/generation tok/s 基准（128/256/512），历史记录持久化 |
| 设置 | 默认采样（temp/topK/topP/minP/repeat）、n_ctx、线程数、mmap、后台自动卸载、HF 端点（hf.co / hf-mirror.com）、gated token、设备信息 |
| 兼容提示 | 按本机 RAM 推荐 ≤60% 内存的模型，超重模型标注警告 |
| 多语言 | 中/英（跟随系统） |

## 技术架构

```
UI (Kotlin + Material3 Views, 单 Activity + 5 Fragment)
 ├─ data/    Settings(SHS) · ChatStore(JSON) · PalStore(JSON) · ModelStore(JSON)
 ├─ engine/  LlamaRuntime —— 单工作线程串行化所有推理访问
 │    └─ modelx.engine.Engine —— JNA 直绑 llama.cpp b12431 C API（无 NDK、无 JNI 胶水）
 └─ net/     Downloader(HttpURLConnection+Range续传) · HfApi(models/tree API)
native: 官方 llama-b12431-bin-android-arm64 预编译 libllama.so + ggml CPU 变体 → jniLibs/arm64-v8a
```

## 构建

```bash
cd android-app
ANDROID_HOME=~/Android/Sdk JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 \
  ~/tools/gradle-8.9/bin/gradle assembleDebug --no-daemon
# 产物 app/build/outputs/apk/debug/app-debug.apk（arm64-v8a，minSdk 26）
```

更新 llama.cpp 版本：从 GitHub Releases 下载 `llama-b<新>-bin-android-arm64.tar.gz`，
替换 `app/src/main/jniLibs/arm64-v8a/` 中 libllama/libggml*/CPU 变体，并核对
`engine/` 下 JNA 结构体与该版本 `include/llama.h` 的字段序。

## 关键坑（已踩过，勿重复）

1. **JNA 结构体按值传参**必须 `extends Structure implements Structure.ByValue`；普通子类按指针传，`llama_model_load_from_file` 等 C 签名按值收参数 → 读到垃圾直接 SIGSEGV。
2. **JNA `boolean` 字段是 4 字节**（Win BOOL 语义），C `bool` 是 1 字节——所有 C bool 字段（含 `llama_context_params` 尾部一堆）声明为 `byte`。
3. **不要用 JNA 接收大结构体按值返回**（`llama_model_default_params` 等）：JNA 漏传隐藏返回指针直接崩。对策：按 b12431 源码手填默认值；`llama_batch` 手动构造（与 `llama_batch_get_one` 零差异）。
4. **插件加载**：ggml 靠 `libggml.so` 的 dlopen 加载 CPU 后端变体；Android 上 app 的 native lib 目录在默认 namespace 内可自动命中（官方 llama-android 同此模式）。桌面复测时须 `cd` 进 lib 目录再跑 JVM（见下）。
5. 不要自己 `System.load` libggml 再让 JNA load libllama——会产生两份 ggml 实例，注册表分裂 "no backends are loaded"。统一走 JNA dlopen。
6. **decode chunk 必须 ≤ 实际 n_batch**（`GGML_ASSERT(n_tokens_all <= cparams.n_batch)`）；Engine 在 load 时把 chunk 锁到 `min(cfg.nBatch, nCtx)`，`nUbatch ≤ nBatch`，防止设置里 n_ctx 改小后崩溃。
7. **跑分结束后必须 `llama_memory_seq_rm(0,-1)` 清 KV**，否则合成语料残留会污染下一轮聊天的前缀复用。

## 桌面推理内核测试（开发用）

引擎源码与 Android 共用，可用 ubuntu-x64 版 .so 在 JVM 上冒烟：

```bash
cd <repo>/.. && # engine/ 与 ubuntu/llama-b12431/ 所在目录
javac -encoding UTF-8 -cp jna.jar -d out engine/modelx/engine/*.java engine-test/Main.java
cd ubuntu/llama-b12431 && java -cp ../../out:../../jna.jar Main . ../../SmolLM2-135M-Q8_0.gguf "你好"
# 期望: SMOKE_OK（加载/流式对话/多轮KV/benchmark 全通过）
```

## 已知限制（二期方向）

- 无 GPU/NPU 加速（官方 android 预编译包为 CPU 版；llama.cpp Vulkan/OpenCL 后端需自编译）
- 无视觉输入、语音（TTS/ASR）、工具调用（Talents）、PalsHub 市场、本地 API Server
- 长会话 Markdown（表格等）渲染为基本样式；无语法高亮

MIT（与参考项目一致）。

## 许可与致谢

- 本项目以 MIT 协议开源（见 `LICENSE`）。
- 推理引擎为 [llama.cpp](https://github.com/ggml-org/llama.cpp)（MIT），通过 JNA 直接调用其官方 `llama-b12431-bin-android-arm64` 预编译库，无需 NDK 编译。
- UI 使用 [Material Components](https://github.com/material-components/material-components-android)（Apache-2.0）与 [Markwon](https://github.com/noties/Markwon)（Apache-2.0）。
- 模型权重（GGUF）由各自权利人发布，需在应用内自行下载，遵循其在 Hugging Face 上的许可协议。
