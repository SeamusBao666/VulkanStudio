// Compiled without instrumentation. Keep the word in the project DSO so the
// hot path needs no pointer chase, TLS, allocation or call into the runner.
static unsigned gate;
static void (*park)(void);

__attribute__((visibility("default"))) unsigned *studio_bind_lifecycle(void (*wait)(void)) {
    park = wait;
    return &gate;
}

__attribute__((visibility("hidden"),always_inline)) void __sanitizer_cov_trace_pc(void) {
    if (__builtin_expect(__atomic_load_n(&gate, __ATOMIC_ACQUIRE) != 0, 0)) park();
}
