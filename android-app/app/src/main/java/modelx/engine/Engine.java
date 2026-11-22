/*
 * 功能描述：llama.cpp 推理引擎封装（JNA 直绑）：聊天模板、KV 前缀复用、流式解码
 * 作者：zhenhua
 * 日期：2026-11-22
 */
package modelx.engine;

import com.sun.jna.Memory;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * ModelX 端侧推理引擎高层封装。
 * 桌面冒烟测试与 Android 应用共用同一份代码。
 * 线程安全：同一个 Engine 实例必须由单个工作线程驱动。
 */
public final class Engine {

    private static LlamaLib lib;
    private static boolean backendInited;

    // llama.cpp load_mode 枚举
    private static final int LOAD_MODE_NONE = 0;
    private static final int LOAD_MODE_MMAP = 1;

    private static final String FALLBACK_TEMPLATE =
            "{% for message in messages %}<|im_start|>{{ message['role'] }}\n"
                    + "{{ message['content'] }}<|im_start|>\n{% endfor %}"
                    + "{% if add_generation_prompt %}<|im_start|>assistant\n{% endif %}";

    public static final class LoadConfig {
        public int nGpuLayers = 0;   // 0 = 纯 CPU（官方 Android 构建无 GPU 后端）
        public int nCtx = 4096;
        public int nBatch = 512;
        public int nThreads = 0;     // 0 = 使用 llama.cpp 默认值
        public boolean mmap = true;
    }

    public static final class Sampling {
        public float temp = 0.7f;
        public int topK = 40;
        public float topP = 0.95f;
        public float minP = 0.05f;
        public float repeatPenalty = 1.1f;
        public int repeatLastN = 64;
        public long seed = 0;        // 0 = 按时间取随机种子
        public int maxTokens = 512;
    }

    public static final class Message {
        public final String role;
        public final String content;

        public Message(String role, String content) {
            this.role = role;
            this.content = content;
        }
    }

    public interface TokenSink {
        void onToken(String piece);

        boolean isAborted();
    }

    public static final class Stats {
        public double promptTokens;
        public double promptTps;
        public double genTokens;
        public double genTps;
    }

    private Pointer model;
    private Pointer ctx;
    private Pointer vocab;
    private Pointer memory;
    private int[] kvTokens = new int[0]; // 当前 KV 缓存中已表示的 token 序列
    private int batchSz = 512; // 实际上下文的 n_batch；解码分批不得超过它

    /** Context window size given at load; 0 when unloaded. Readable from any thread. */
    public volatile int ctxTotal;
    /** Tokens currently occupying the KV cache (prompt + generated). Readable from any thread. */
    public volatile int kvUsed;
    /** How many oldest non-system messages the last chat() call dropped to fit the window. */
    public volatile int lastTrimmed;

    // ---- 动态库加载 ----

    /** Load .so files from a directory (desktop testing). */
    public static synchronized void initLibs(File dir) {
        if (lib != null) return;
        // 让 JNA 只 dlopen 一次 libllama.so（连同同目录下的依赖库）。
        // 若自行 System.load，会在独立链接空间中产生重复的 ggml 实例，
        // 导致 CPU 后端注册失败。
        System.setProperty("jna.library.path", dir.getAbsolutePath());
        bind(null);
    }

    /** Load via jniLibs (Android). nativeLibDir = applicationInfo.nativeLibraryDir on disk. */
    public static synchronized void initLibsAndroid(String nativeLibDir) {
        if (lib != null) return;
        System.loadLibrary("ggml-base");
        System.loadLibrary("ggml");
        System.loadLibrary("llama");
        bind(nativeLibDir);
    }

    private static void bind(String nativeLibDir) {
        // 对齐桌面 ctypes 验证过的顺序：先显式 dlopen libggml.so，
        // 再加载 libllama.so；后端初始化与 load_all 都通过 ggml 句柄调用。
        com.sun.jna.NativeLibrary.getInstance("ggml");
        lib = com.sun.jna.Native.load("llama", LlamaLib.class);
        LlamaLib g = com.sun.jna.Native.load("ggml", LlamaLib.class);
        if (!backendInited) {
            lib.llama_backend_init();
            System.err.println("dev_count before load_all: " + g.ggml_backend_dev_count());
            // 后端发现机制要求列举真实磁盘目录；APK 内没有这样的目录，
            // 因此指向解包后的 nativeLibDir；失败则回退为扫描当前目录。
            if (nativeLibDir != null && new java.io.File(nativeLibDir).isDirectory()) {
                g.ggml_backend_load_all_from_path(nativeLibDir);
            } else {
                g.ggml_backend_load_all();
            }
            System.err.println("dev_count after load_all: " + g.ggml_backend_dev_count());
            backendInited = true;
        }
    }

    public static String llamaVersion() {
        return lib == null ? null : lib.llama_version();
    }

    // ---- 模型生命周期 ----

    public void load(String path, LoadConfig cfg) {
        if (model != Pointer.NULL && model != null) unload();
        // 默认值对齐 b12431 的 llama_model_default_params()（见 src/llama-model.cpp）。
        // JNA 无法接收大体积值返回结构体，因此由我们手动填充。
        LlamaLib.ModelParams mp = new LlamaLib.ModelParams();
        mp.nGpuLayers = cfg.nGpuLayers;
        mp.splitMode = 1;              // LLAMA_SPLIT_MODE_LAYER（按层切分）
        mp.loadMode = cfg.mmap ? LOAD_MODE_MMAP : LOAD_MODE_NONE;
        mp.lazyMode = 1;               // LLAMA_LAZY_MODE_AUTO
        mp.useExtraBufts = 1;
        model = lib.llama_model_load_from_file(path, mp);
        if (model == null || model == Pointer.NULL) {
            throw new IllegalStateException("model load failed: " + path);
        }
        vocab = lib.llama_model_get_vocab(model);
        // 默认值对齐 b12431 的 llama_context_default_params()（src/llama-context.cpp）。
        LlamaLib.ContextParams cp = new LlamaLib.ContextParams();
        cp.nCtx = cfg.nCtx;
        int nb = Math.max(8, Math.min(cfg.nBatch > 0 ? cfg.nBatch : 512, cfg.nCtx));
        batchSz = nb;
        cp.nBatch = nb;
        cp.nUbatch = Math.min(512, nb);
        cp.nSeqMax = 1;
        cp.nOutputsMaxPerSeq = 1;
        int dThreads = Math.max(1, Math.min(Runtime.getRuntime().availableProcessors(), 8));
        cp.nThreads = cfg.nThreads > 0 ? cfg.nThreads : dThreads;
        cp.nThreadsBatch = cfg.nThreads > 0 ? cfg.nThreads : dThreads;
        cp.ropeScalingType = -1;       // 未指定（跟随模型）
        cp.poolingType = -1;           // 未指定
        cp.attentionType = -1;         // 未指定（跟随模型）
        cp.flashAttnType = -1;         // 自动
        cp.yarnExtFactor = -1.0f;
        cp.yarnAttnFactor = -1.0f;
        cp.yarnBetaFast = -1.0f;
        cp.yarnBetaSlow = -1.0f;
        cp.typeK = 1;                  // KV K 缓存类型 GGML_TYPE_F16
        cp.typeV = 1;                  // KV V 缓存类型 GGML_TYPE_F16
        cp.offloadKqv = 1;
        cp.noPerf = 1;
        cp.opOffload = 1;
        cp.swaFull = 1;
        ctx = lib.llama_init_from_model(model, cp);
        if (ctx == null || ctx == Pointer.NULL) {
            lib.llama_model_free(model);
            model = null;
            throw new IllegalStateException("context init failed (n_ctx=" + cfg.nCtx + ")");
        }
        memory = lib.llama_get_memory(ctx);
        kvTokens = new int[0];
        kvUsed = 0;
        ctxTotal = cfg.nCtx;
    }

    public boolean isLoaded() {
        return ctx != null && ctx != Pointer.NULL;
    }

    public void unload() {
        if (ctx != null && ctx != Pointer.NULL) lib.llama_free(ctx);
        if (model != null && model != Pointer.NULL) lib.llama_model_free(model);
        ctx = null;
        model = null;
        vocab = null;
        memory = null;
        kvTokens = new int[0];
        ctxTotal = 0;
        kvUsed = 0;
        batchSz = 512;
    }

    public String modelDesc() {
        byte[] buf = new byte[256];
        lib.llama_model_desc(model, buf, buf.length);
        String desc = new String(buf, StandardCharsets.UTF_8).trim();
        long bytes = lib.llama_model_size(model);
        int ftype = lib.llama_model_ftype(model);
        return desc + " | ftype=" + ftype + " | tensors=" + (bytes / (1024 * 1024)) + " MiB";
    }

    public int nCtxTrain() {
        return lib.llama_model_n_ctx_train(model);
    }

    // ---- 生成 ----

    /** 执行一次对话生成；流式回调增量文本并返回完整回答。 */
    public String chat(List<Message> messages, Sampling sp, TokenSink sink) {
        if (!isLoaded()) throw new IllegalStateException("model not loaded");
        lastTrimmed = 0;
        List<Message> msgs = new ArrayList<>(messages);
        // 为回答预留空间；若套用模板后的提示词超出上下文窗口，
        // 则丢弃最旧的对话轮次（绝不丢系统提示词与当前输入）。
        int reserve = (sp == null ? 512 : sp.maxTokens) + 64;
        int budget = ctxTotal - reserve;
        if (budget < 64) budget = 64;
        int[] tokens;
        while (true) {
            String prompt = applyTemplate(msgs);
            tokens = tokenizePrompt(prompt);
            if (tokens.length <= budget) break;
            if (!dropOldestTurn(msgs)) break; // 已无可丢弃轮次：硬着头皮试一次
            lastTrimmed++;
        }

        // 同步 KV 缓存：找到公共前缀，丢弃分歧的尾部。
        int common = 0;
        while (common < tokens.length && common < kvTokens.length
                && tokens[common] == kvTokens[common]) common++;
        if (common < kvTokens.length) {
            lib.llama_memory_seq_rm(memory, 0, common, -1);
        } else if (common == 0 && kvTokens.length == 0) {
            lib.llama_memory_seq_rm(memory, 0, 0, -1); // 保险起见：清除可能残留的旧 seq 数据
        }

        Stats st = new Stats();
        decodeRange(tokens, common, 0, sink, st, true);

        Pointer chain = buildChain(sp);
        StringBuilder full = new StringBuilder();
        try {
            int maxTok = sp == null ? 512 : sp.maxTokens;
            ByteArrayOutputStream pending = new ByteArrayOutputStream();
            int produced = 0;
            long t0 = System.nanoTime();
            java.util.List<Integer> all = new java.util.ArrayList<>(tokens.length + maxTok);
            for (int t : tokens) all.add(t);
            TokenSink counting = sink == null ? null : new TokenSink() {
                @Override
                public void onToken(String piece) {
                    full.append(piece);
                    sink.onToken(piece);
                }

                @Override
                public boolean isAborted() {
                    return sink.isAborted();
                }
            };
            if (sink == null) {
                counting = new TokenSink() {
                    @Override
                    public void onToken(String piece) {
                        full.append(piece);
                    }

                    @Override
                    public boolean isAborted() {
                        return false;
                    }
                };
            }
            while (produced < maxTok) {
                if (counting.isAborted()) break;
                int token = lib.llama_sampler_sample(chain, ctx, -1);
                if (lib.llama_vocab_is_eog(vocab, token)) break;
                // 解码刚采样出的 token，继续生成
                decodeRange(single(token), 0, 0, null, st, false);
                all.add(token);
                emitPiece(pending, token, counting);
                produced++;
            }
            flushPending(pending, counting);
            int[] finalTokens = new int[all.size()];
            for (int i = 0; i < finalTokens.length; i++) finalTokens[i] = all.get(i);
            kvTokens = finalTokens;
            kvUsed = finalTokens.length;
            double genSec = (System.nanoTime() - t0) / 1e9;
            st.genTokens = produced;
            st.genTps = genSec > 0 ? produced / genSec : 0;
        } finally {
            lib.llama_sampler_free(chain);
        }
        lastStats = st;
        return full.toString();
    }

    /** 不流式的简化补全，直接返回全文（跑分等场景）。 */
    public String complete(List<Message> messages, Sampling sp) {
        StringBuilder sb = new StringBuilder();
        chat(messages, sp, new TokenSink() {
            @Override
            public void onToken(String piece) {
                sb.append(piece);
            }

            @Override
            public boolean isAborted() {
                return false;
            }
        });
        return sb.toString();
    }

    public Stats lastStats;

    /** 跑分：固定合成提示词，返回 {promptTps, genTps}。 */
    public double[] benchmark(int nTokens, Sampling sp) {
        StringBuilder p = new StringBuilder();
        String unit = "In a distant land of algorithms and data structures, scholars "
                + "debated the merits of caches, tries and balanced trees. ";
        while (count(p.toString()) < nTokens / 2) p.append(unit);
        List<Message> msgs = new ArrayList<>();
        msgs.add(new Message("user", p.toString()));
        Stats st = new Stats();
        String prompt = applyTemplate(msgs);
        int[] tokens = tokenizePrompt(prompt);
        lib.llama_memory_seq_rm(memory, 0, 0, -1);
        kvTokens = new int[0];
        long t0 = System.nanoTime();
        decodeRange(tokens, 0, Integer.MAX_VALUE, null, st, false);
        double promptSec = (System.nanoTime() - t0) / 1e9;
        Pointer chain = buildChain(sp);
        long t1 = System.nanoTime();
        int produced = 0;
        try {
            while (produced < nTokens) {
                int token = lib.llama_sampler_sample(chain, ctx, -1);
                if (lib.llama_vocab_is_eog(vocab, token)) break;
                decodeRange(single(token), 0, 1, null, st, false);
                produced++;
            }
        } finally {
            lib.llama_sampler_free(chain);
        }
        double genSec = (System.nanoTime() - t1) / 1e9;
        // 跑分后 KV 里是合成 token；清空以便后续对话干净地重新同步。
        lib.llama_memory_seq_rm(memory, 0, 0, -1);
        kvTokens = new int[0];
        kvUsed = 0;
        return new double[]{
                promptSec > 0 ? tokens.length / promptSec : 0,
                genSec > 0 ? produced / genSec : 0
        };
    }

    public void clearKv() {
        if (isLoaded()) {
            lib.llama_memory_seq_rm(memory, 0, 0, -1);
            kvTokens = new int[0];
            kvUsed = 0;
        }
    }

    /** 丢弃最旧的一组 user（及其回复）轮次；绝不丢系统提示词或最后一条消息。 */
    private static boolean dropOldestTurn(List<Message> msgs) {
        for (int i = 0; i < msgs.size() - 1; i++) {
            if (!"system".equals(msgs.get(i).role)) {
                msgs.remove(i);
                if (i < msgs.size() && "assistant".equals(msgs.get(i).role)) msgs.remove(i);
                return true;
            }
        }
        return false;
    }

    // ---- 内部实现 ----

    private int count(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        int[] out = new int[b.length + 16];
        int n = lib.llama_tokenize(vocab, b, b.length, out, out.length, false, true);
        return Math.max(n, 0);
    }

    private String applyTemplate(List<Message> messages) {
        // 缓冲区按 UTF-8 字节数分配（中日韩字符占 3 字节；按字符数×2 会分配不足，
        // 原生写入越界 -> 下面转字符串时抛 StringIndexOutOfBoundsException）。
        int total = 0;
        for (Message m : messages)
            total += m.content.getBytes(StandardCharsets.UTF_8).length
                   + m.role.getBytes(StandardCharsets.UTF_8).length + 32;
        byte[] buf = new byte[Math.max(total + 256, 256)];
        Pointer tmpl = lib.llama_model_chat_template(model, null);
        String tmplStr = tmpl == null || tmpl == Pointer.NULL ? null : tmpl.getString(0);
        if (tmplStr == null || tmplStr.isEmpty()) tmplStr = FALLBACK_TEMPLATE;
        LlamaLib.ChatMessage proto = new LlamaLib.ChatMessage();
        Structure[] arr = proto.toArray(messages.size());
        for (int i = 0; i < messages.size(); i++) {
            LlamaLib.ChatMessage cm = (LlamaLib.ChatMessage) arr[i];
            cm.role = messages.get(i).role;
            cm.content = messages.get(i).content;
            cm.write();
        }
        int len = lib.llama_chat_apply_template(tmplStr, arr[0].getPointer(),
                messages.size(), true, buf, buf.length);
        // 缓冲区不足时原生函数返回所需大小：扩大后重试。
        while (len >= buf.length) {
            buf = new byte[Math.max(buf.length * 2, len + 64)];
            len = lib.llama_chat_apply_template(tmplStr, arr[0].getPointer(),
                    messages.size(), true, buf, buf.length);
        }
        if (len < 0) throw new IllegalStateException("chat template failed (" + len + ")");
        String out = new String(buf, 0, len, StandardCharsets.UTF_8);
        return out;
    }

    private int[] tokenizePrompt(String prompt) {
        byte[] b = prompt.getBytes(StandardCharsets.UTF_8);
        int[] out = new int[b.length + 32];
        int n = lib.llama_tokenize(vocab, b, b.length, out, out.length, true, true);
        while (n < 0) {
            out = new int[out.length * 2];
            n = lib.llama_tokenize(vocab, b, b.length, out, out.length, true, true);
            if (n < 0 && out.length > 1 << 22) throw new IllegalStateException("tokenize failed");
        }
        int[] tokens = new int[n];
        System.arraycopy(out, 0, tokens, 0, n);
        return tokens;
    }

    private void decodeRange(int[] tokens, int from, int unused, TokenSink sink, Stats st,
                             boolean measurePrompt) {
        if (from >= tokens.length) return;
        Memory mem = new Memory(tokens.length * 4L);
        mem.write(0, tokens, 0, tokens.length);
        int nBatch = batchSz;
        long t0 = System.nanoTime();
        for (int i = from; i < tokens.length; i += nBatch) {
            int chunk = Math.min(nBatch, tokens.length - i);
            // 等价于 llama_batch_get_one：位置自动递增、seq 为 0、仅最后一个 token 需要 logits。
            LlamaLib.Batch batch = new LlamaLib.Batch();
            batch.nTokens = chunk;
            batch.token = mem.share(i * 4L);
            batch.embd = null;
            batch.pos = null;
            batch.nSeqId = null;
            batch.seqId = null;
            batch.logits = null;
            batch.write();
            int r = lib.llama_decode(ctx, batch);
            if (r != 0) throw new IllegalStateException("llama_decode failed: " + r);
        }
        if (measurePrompt) {
            double sec = (System.nanoTime() - t0) / 1e9;
            st.promptTokens = tokens.length - from;
            st.promptTps = sec > 0 ? st.promptTokens / sec : 0;
        }
    }

    private int[] single(int token) {
        return new int[]{token};
    }

    private Pointer buildChain(Sampling sp) {
        if (sp == null) sp = new Sampling();
        LlamaLib.SamplerChainParams scp = new LlamaLib.SamplerChainParams();
        scp.noPerf = 0;
        Pointer chain = lib.llama_sampler_chain_init(scp);
        lib.llama_sampler_chain_add(chain, lib.llama_sampler_init_top_k(sp.topK));
        lib.llama_sampler_chain_add(chain, lib.llama_sampler_init_top_p(sp.topP, 1));
        lib.llama_sampler_chain_add(chain, lib.llama_sampler_init_min_p(sp.minP, 1));
        if (sp.repeatPenalty > 1.0f && sp.repeatLastN > 0) {
            lib.llama_sampler_chain_add(chain, lib.llama_sampler_init_penalties(
                    lib.llama_vocab_n_tokens(vocab), sp.repeatLastN, sp.repeatPenalty, 0f, 0f));
        }
        lib.llama_sampler_chain_add(chain,
                sp.temp <= 0f ? lib.llama_sampler_init_greedy() : lib.llama_sampler_init_temp(sp.temp));
        long seed = sp.seed != 0 ? sp.seed : System.nanoTime() & 0x7fffffffL;
        lib.llama_sampler_chain_add(chain, lib.llama_sampler_init_dist(seed));
        return chain;
    }

    // 增量输出 UTF-8（一个 token 可能截断多字节字符）
    private final byte[] pieceBuf = new byte[128];

    private void emitPiece(ByteArrayOutputStream pending, int token, TokenSink sink) {
        int n = lib.llama_token_to_piece(vocab, token, pieceBuf, pieceBuf.length, 0, false);
        if (n <= 0) return;
        pending.write(pieceBuf, 0, Math.min(n, pieceBuf.length));
        if (sink != null) {
            byte[] all = pending.toByteArray();
            int complete = completeUtf8Length(all);
            if (complete > 0) {
                sink.onToken(new String(all, 0, complete, StandardCharsets.UTF_8));
                pending.reset();
                if (complete < all.length) pending.write(all, complete, all.length - complete);
            }
        }
    }

    private void flushPending(ByteArrayOutputStream pending, TokenSink sink) {
        if (sink != null && pending.size() > 0) {
            sink.onToken(new String(pending.toByteArray(), StandardCharsets.UTF_8));
        }
        pending.reset();
    }

    /** 返回最长合法 UTF-8 前缀的长度；结尾不完整的字节序列不计入。 */
    static int completeUtf8Length(byte[] b) {
        int i = b.length;
        // 从尾部回退穿过后续字节（10xxxxxx），最多回退 3 个
        int back = 0;
        while (i > 0 && back < 4 && (b[i - 1] & 0xC0) == 0x80) {
            i--;
            back++;
        }
        if (i == 0) return b.length - back >= 0 && back == 0 ? b.length : b.length - Math.min(back, b.length);
        int lead = b[i - 1] & 0xFF;
        int need;
        if (lead < 0x80) need = 1;
        else if ((lead & 0xE0) == 0xC0) need = 2;
        else if ((lead & 0xF0) == 0xE0) need = 3;
        else if ((lead & 0xF8) == 0xF0) need = 4;
        else return b.length; // 非法字节，直接放行
        int have = b.length - (i - 1);
        return have >= need ? b.length : i - 1;
    }
}
