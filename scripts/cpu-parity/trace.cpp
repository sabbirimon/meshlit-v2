// Trace the fixed prefix from the Qwen2.5 token-eight regression, on the installed CPU backend.
#include "llama.h"
#include "ggml-backend.h"
#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <vector>

static bool trace(ggml_tensor * t, bool ask, void *) {
    if (t->type != GGML_TYPE_F32 || !ggml_is_contiguous(t) || t->ne[0] <= 0 || t->ne[0] > 200000) return false;
    if (ask) return true;
    const size_t bytes = size_t(t->ne[0]) * sizeof(float);
    std::vector<float> row(t->ne[0]);
    ggml_backend_tensor_get(t, row.data(), ggml_nbytes(t) - bytes, bytes);
    // One bounded binary row per graph operation. Diagnostics go to stderr.
    std::printf("%s\t%s\t%zu\n", t->name, ggml_op_name(t->op), row.size());
    if (std::fwrite(row.data(), 1, bytes, stdout) != bytes) std::abort();
    return true;
}

int main(int argc, char **argv) {
    if (argc != 2) return 2;
    ggml_backend_load_all();
    auto mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    mp.use_extra_bufts = false;
    auto *model = llama_model_load_from_file(argv[1], mp);
    if (!model) return 3;
    auto cp = llama_context_default_params();
    cp.n_ctx = 256;
    cp.n_threads = cp.n_threads_batch = 2;
    cp.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_DISABLED;
    cp.cb_eval = trace;
    auto *ctx = llama_init_from_model(model, cp);
    if (!ctx) return 4;
    llama_token tokens[] = {12522,5193,264,882,11,1052,572,264,883,6941,3757};
    const int rc = llama_decode(ctx, llama_batch_get_one(tokens, sizeof(tokens)/sizeof(tokens[0])));
    if (rc == 0) {
        const auto *logits = llama_get_logits_ith(ctx, -1);
        const auto count = llama_vocab_n_tokens(llama_model_get_vocab(model));
        std::fprintf(stderr, "next_token=%td\n", std::max_element(logits, logits + count) - logits);
    }
    llama_free(ctx);
    llama_model_free(model);
    llama_backend_free();
    return rc != 0;
}
