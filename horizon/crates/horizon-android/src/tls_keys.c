//! Rust's `std` implements `thread_local!` with a `pthread_key_create` key on Android (the target
//! has `target_thread_local = 0`, so even `const` thread-locals use one). bionic's
//! `PTHREAD_KEYS_MAX` is 128 for the whole process, and Horizon plus its dependencies cross that at
//! world join ("fatal runtime error: out of TLS keys").
//!
//! This shim keeps our library's keys in per-thread heap tables instead, using one real bionic key
//! only to find the table and run its destructors when a thread exits. The linker's `--wrap` flags
//! redirect every `pthread_key_*`/`pthread_*specific` reference in this shared object (Rust `std`,
//! the client, and the statically linked C dependencies) here; libc, ART and `libc++_shared.so`
//! keep using bionic's own key table.

#define _GNU_SOURCE
#include <errno.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stddef.h>
#include <stdlib.h>

// Generous: Rust's std already uses a few dozen, and Horizon's crates a few more. Each thread that
// touches TLS allocates one table (8 KiB) on first use and frees it at thread exit.
#define HORIZON_TLS_KEYS 1024
// Fake keys are far above bionic's 0..127 range, so they cannot collide with a real key that
// another library created and passed to us.
#define HORIZON_TLS_BASE 0x40000000

extern int __real_pthread_key_create(pthread_key_t *key,
                                     void (*destructor)(void *));
extern int __real_pthread_key_delete(pthread_key_t key);
extern void *__real_pthread_getspecific(pthread_key_t key);
extern int __real_pthread_setspecific(pthread_key_t key, const void *value);

typedef struct {
    void *values[HORIZON_TLS_KEYS];
} HorizonSlots;

static _Atomic int next_key;
static void (*destructors[HORIZON_TLS_KEYS])(void *);

// One real key per process. Its value is the calling thread's HorizonSlots*, and bionic calls
// run_destructors with it at thread exit. Deliberately no `_Thread_local`: the NDK compiles that as
// emulated TLS on Android, which itself calls the pthread key functions we are wrapping.
static pthread_key_t slots_key;
static pthread_once_t slots_key_once = PTHREAD_ONCE_INIT;
static int slots_key_ready;

static void run_destructors(void *value) {
    HorizonSlots *slots = (HorizonSlots *)value;
    if (slots == NULL) {
        return;
    }
    // bionic clears a key's value before calling its destructor. Point it back at the table so a
    // destructor that calls setspecific writes here instead of allocating a second table.
    __real_pthread_setspecific(slots_key, slots);
    for (int round = 0; round < 4; round++) {
        int ran = 0;
        for (int i = 0; i < HORIZON_TLS_KEYS; i++) {
            void *stored = slots->values[i];
            if (stored == NULL) {
                continue;
            }
            slots->values[i] = NULL;
            void (*destructor)(void *) = destructors[i];
            if (destructor != NULL) {
                destructor(stored);
                ran = 1;
            }
        }
        if (!ran) {
            break;
        }
    }
    __real_pthread_setspecific(slots_key, NULL);
    free(slots);
}

static void create_slots_key(void) {
    if (__real_pthread_key_create(&slots_key, run_destructors) == 0) {
        slots_key_ready = 1;
    }
}

static void ensure_key(void) {
    pthread_once(&slots_key_once, create_slots_key);
}

static HorizonSlots *existing_slots(void) {
    ensure_key();
    if (!slots_key_ready) {
        return NULL;
    }
    return (HorizonSlots *)__real_pthread_getspecific(slots_key);
}

static HorizonSlots *make_slots(void) {
    HorizonSlots *slots = existing_slots();
    if (slots == NULL && slots_key_ready) {
        slots = calloc(1, sizeof(HorizonSlots));
        if (slots != NULL) {
            __real_pthread_setspecific(slots_key, slots);
        }
    }
    return slots;
}

static int slot(pthread_key_t key) {
    if (key < HORIZON_TLS_BASE) {
        return -1;
    }
    int index = key - HORIZON_TLS_BASE;
    return index < HORIZON_TLS_KEYS ? index : -1;
}

int __wrap_pthread_key_create(pthread_key_t *key,
                              void (*destructor)(void *)) {
    int index = atomic_fetch_add(&next_key, 1);
    if (index >= HORIZON_TLS_KEYS) {
        return EAGAIN;
    }
    destructors[index] = destructor;
    if (key != NULL) {
        *key = HORIZON_TLS_BASE + index;
    }
    return 0;
}

int __wrap_pthread_key_delete(pthread_key_t key) {
    int index = slot(key);
    if (index < 0) {
        return __real_pthread_key_delete(key);
    }
    destructors[index] = NULL;
    HorizonSlots *slots = existing_slots();
    if (slots != NULL) {
        slots->values[index] = NULL;
    }
    return 0;
}

void *__wrap_pthread_getspecific(pthread_key_t key) {
    int index = slot(key);
    if (index < 0) {
        return __real_pthread_getspecific(key);
    }
    HorizonSlots *slots = existing_slots();
    return slots != NULL ? slots->values[index] : NULL;
}

int __wrap_pthread_setspecific(pthread_key_t key, const void *value) {
    int index = slot(key);
    if (index < 0) {
        return __real_pthread_setspecific(key, value);
    }
    HorizonSlots *slots = make_slots();
    if (slots == NULL) {
        return ENOMEM;
    }
    slots->values[index] = (void *)value;
    return 0;
}
