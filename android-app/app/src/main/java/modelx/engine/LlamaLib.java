/*
 * 功能描述：llama.cpp C API 的 JNA 接口声明
 * 作者：zhenhua
 * 日期：2026-11-20
 */
package modelx.engine;

import com.sun.jna.Library;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;

import java.util.Arrays;
import java.util.List;

/**
 * llama.cpp b12431 C API 的 JNA 绑定（仅 ModelX 用到的子集）。
 * 结构体字段顺序与 include/llama.h 严格一致。
 */
public interface LlamaLib extends Library {

    // ---- 结构体（与 llama.h b12431 一致） ----

    class ModelParams extends Structure implements Structure.ByValue {
        public Pointer devices;
        public Pointer tensorBuftOverrides;
        public int nGpuLayers;
        public int splitMode;
        public int loadMode;
        public int lazyMode;
        public int mainGpu;
        public Pointer tensorSplit;
        public Pointer progressCallback;
        public Pointer progressCallbackUserData;
        public Pointer kvOverrides;
        public byte vocabOnly;
        public byte checkTensors;
        public byte useExtraBufts;
        public byte noHost;
        public byte noAlloc;
        public byte loadMtp;

        @Override
        protected List<String> getFieldOrder() {
            return Arrays.asList("devices", "tensorBuftOverrides", "nGpuLayers", "splitMode",
                    "loadMode", "lazyMode", "mainGpu", "tensorSplit", "progressCallback",
                    "progressCallbackUserData", "kvOverrides", "vocabOnly", "checkTensors",
                    "useExtraBufts", "noHost", "noAlloc", "loadMtp");
        }
    }

    class ContextParams extends Structure implements Structure.ByValue {
        public int nCtx;
        public int nBatch;
        public int nUbatch;
        public int nSeqMax;
        public int nRsSeq;
        public int nOutputsMax;
        public int nOutputsMaxPerSeq;
        public int nThreads;
        public int nThreadsBatch;
        public int ctxType;
        public int ropeScalingType;
        public int poolingType;
        public int attentionType;
        public int flashAttnType;
        public float ropeFreqBase;
        public float ropeFreqScale;
        public float yarnExtFactor;
        public float yarnAttnFactor;
        public float yarnBetaFast;
        public float yarnBetaSlow;
        public int yarnOrigCtx;
        public Pointer cbEval;
        public Pointer cbEvalUserData;
        public int typeK;
        public int typeV;
        public long moeCacheSize;
        public float moeCacheCpuShare;
        public Pointer abortCallback;
        public Pointer abortCallbackData;
        public byte embeddings;
        public byte offloadKqv;
        public byte noPerf;
        public byte opOffload;
        public byte swaFull;
        public byte kvUnified;
        public Pointer samplers;
        public long nSamplers;
        public Pointer ctxOther;

        @Override
        protected List<String> getFieldOrder() {
            return Arrays.asList("nCtx", "nBatch", "nUbatch", "nSeqMax", "nRsSeq", "nOutputsMax",
                    "nOutputsMaxPerSeq", "nThreads", "nThreadsBatch", "ctxType", "ropeScalingType",
                    "poolingType", "attentionType", "flashAttnType", "ropeFreqBase", "ropeFreqScale",
                    "yarnExtFactor", "yarnAttnFactor", "yarnBetaFast", "yarnBetaSlow", "yarnOrigCtx",
                    "cbEval", "cbEvalUserData", "typeK", "typeV", "moeCacheSize", "moeCacheCpuShare",
                    "abortCallback", "abortCallbackData", "embeddings", "offloadKqv", "noPerf",
                    "opOffload", "swaFull", "kvUnified", "samplers", "nSamplers", "ctxOther");
        }
    }

    class SamplerChainParams extends Structure implements Structure.ByValue {
        public byte noPerf;

        @Override
        protected List<String> getFieldOrder() {
            return Arrays.asList("noPerf");
        }
    }

    class Batch extends Structure implements Structure.ByValue {
        public int nTokens;
        public Pointer token;
        public Pointer embd;
        public Pointer pos;
        public Pointer nSeqId;
        public Pointer seqId;
        public Pointer logits;

        @Override
        protected List<String> getFieldOrder() {
            return Arrays.asList("nTokens", "token", "embd", "pos", "nSeqId", "seqId", "logits");
        }
    }

    class ChatMessage extends Structure {
        public String role;
        public String content;

        @Override
        protected List<String> getFieldOrder() {
            return Arrays.asList("role", "content");
        }
    }

    // ---- 函数 ----

    String llama_version();

    void llama_backend_init();

    /** Exported from libggml.so; reachable via dlsym through libllama's dep graph.
     *  v1.0 起必须在加载模型前调用它注册 CPU 后端。 */
    void ggml_backend_load_all();
    void ggml_backend_load_all_from_path(String dir);

    int ggml_backend_dev_count();

    void llama_backend_free();

    ModelParams llama_model_default_params();

    ContextParams llama_context_default_params();

    SamplerChainParams llama_sampler_chain_default_params();

    Pointer llama_model_load_from_file(String pathModel, ModelParams params);

    void llama_model_free(Pointer model);

    Pointer llama_init_from_model(Pointer model, ContextParams params);

    void llama_free(Pointer ctx);

    Pointer llama_model_get_vocab(Pointer model);

    int llama_vocab_n_tokens(Pointer vocab);

    boolean llama_vocab_is_eog(Pointer vocab, int token);

    int llama_model_n_ctx_train(Pointer model);

    int llama_model_desc(Pointer model, byte[] buf, int len);

    int llama_model_ftype(Pointer model);

    long llama_model_size(Pointer model);

    Pointer llama_model_chat_template(Pointer model, String name);

    int llama_chat_apply_template(String tmpl, Pointer chat, int nMsg, boolean addAss,
                                  byte[] buf, int length);

    int llama_tokenize(Pointer vocab, byte[] text, int textLen, int[] tokens, int nTokensMax,
                       boolean addSpecial, boolean parseSpecial);

    int llama_token_to_piece(Pointer vocab, int token, byte[] buf, int length, int lstrip,
                             boolean special);

    Batch llama_batch_get_one(Pointer tokens, int nTokens);

    int llama_decode(Pointer ctx, Batch batch);

    Pointer llama_get_memory(Pointer ctx);

    boolean llama_memory_seq_rm(Pointer mem, int seqId, int p0, int p1);

    Pointer llama_sampler_chain_init(SamplerChainParams params);

    void llama_sampler_chain_add(Pointer chain, Pointer smpl);

    Pointer llama_sampler_init_greedy();

    Pointer llama_sampler_init_dist(long seed);

    Pointer llama_sampler_init_top_k(int k);

    Pointer llama_sampler_init_top_p(float p, long minKeep);

    Pointer llama_sampler_init_min_p(float p, long minKeep);

    Pointer llama_sampler_init_temp(float t);

    Pointer llama_sampler_init_penalties(int nVocab, int penaltyLastN, float penaltyRepeat,
                                         float penaltyFreq, float penaltyPresent);

    int llama_sampler_sample(Pointer smpl, Pointer ctx, int idx);

    void llama_sampler_free(Pointer smpl);
}
