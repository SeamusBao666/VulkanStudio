// Compiled once per build *without* coverage instrumentation. The Clang edge
// callback suspends project threads at their next code boundary. Driver and
// Android service threads stay responsive to resume and stop. No trace is saved.
#include <unistd.h>

static unsigned *gate;
// Only the visit worker may finish its exit callback while the program is paused.
static _Thread_local unsigned *closing;
__attribute__((visibility("default"))) void studio_visit_thread(unsigned *flag) {
    closing=flag;
}
__attribute__((visibility("default"))) void studio_bind_lifecycle(unsigned *shared) {
    __atomic_store_n(&gate,shared,__ATOMIC_RELEASE);
}

__attribute__((visibility("hidden"))) void __sanitizer_cov_trace_pc(void) {
    unsigned *state=__atomic_load_n(&gate,__ATOMIC_ACQUIRE);
    if (!state || __builtin_expect(__atomic_load_n(state,__ATOMIC_RELAXED)==0,1)) return;
    do {
        if (closing && __atomic_load_n(closing,__ATOMIC_ACQUIRE)) return;
        unsigned pending=1;
        __atomic_compare_exchange_n(state,&pending,2,0,__ATOMIC_ACQ_REL,__ATOMIC_ACQUIRE);
        if (__atomic_load_n(state,__ATOMIC_ACQUIRE)==0) return;
        usleep(16000);
    } while (__atomic_load_n(state,__ATOMIC_ACQUIRE)!=0);
}
