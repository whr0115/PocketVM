#ifndef _XOPEN_SOURCE
#define _XOPEN_SOURCE 600   /* glibc 下让 posix_openpt/grantpt/ptsname_r 可见；bionic 忽略 */
#endif

/*
 * PocketVM 自研核心：创建伪终端 → fork → 在子进程里 exec 起 Linux 会话。
 *
 * 链路：posix_openpt(O_RDWR|O_NOCTTY) → grantpt → unlockpt → ptsname_r
 *       → fork → [child] setsid → open(slave) → TIOCSWINSZ → dup2(0/1/2)
 *       → setenv(...) → execvp(...)
 *       → [parent] 把 master fd 交给 Java 层直接读写（IO 不经过 JNI 热路径）
 *
 * 约定：createPty 返回 jlong，高 32 位 = master fd，低 32 位 = 子进程 pid。
 *      这样不需要全局状态，多个会话天然互不干扰。
 *
 * 注意：fork 之后的子进程绝不回调 JNI（JVM 状态在 fork 后不可靠），
 *      所以 argv / env 全部在 fork 之前转成纯 C 字符串。
 */

#include <jni.h>
#include <android/log.h>

#include <stdlib.h>
#include <string.h>
#include <pty.h>
#include <fcntl.h>
#include <unistd.h>
#include <errno.h>
#include <signal.h>
#include <stdint.h>
#include <termios.h>
#include <sys/ioctl.h>
#include <sys/wait.h>

#define TAG "PocketVM-PTY"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

/* ---------- jobjectArray(String[]) -> char** ---------- */
static char **jstrarray_to_c(JNIEnv *env, jobjectArray arr) {
    if (arr == NULL) return NULL;
    jsize n = (*env)->GetArrayLength(env, arr);
    char **out = (char **)calloc((size_t)n + 1, sizeof(char *));
    if (!out) return NULL;
    for (jsize i = 0; i < n; i++) {
        jstring s = (jstring)(*env)->GetObjectArrayElement(env, arr, i);
        const char *c = (*env)->GetStringUTFChars(env, s, NULL);
        out[i] = strdup(c ? c : "");
        if (c) (*env)->ReleaseStringUTFChars(env, s, c);
        (*env)->DeleteLocalRef(env, s);
    }
    return out;
}

static void free_carray(char **a) {
    if (!a) return;
    for (char **p = a; *p; p++) free(*p);
    free(a);
}

/* ---------- createPty ---------- */
static jlong native_create(JNIEnv *env, jobject thiz, jobjectArray jargv,
                           jobjectArray jenv, jint rows, jint cols) {
    (void)thiz;
    char **argv = jstrarray_to_c(env, jargv);
    char **envv = jstrarray_to_c(env, jenv);
    if (!argv || !argv[0]) {
        free_carray(argv);
        free_carray(envv);
        return -1;
    }

    int mfd = posix_openpt(O_RDWR | O_NOCTTY);
    if (mfd < 0) { LOGE("posix_openpt: %s", strerror(errno)); goto fail; }
    if (grantpt(mfd) < 0 || unlockpt(mfd) < 0) {
        LOGE("grantpt/unlockpt: %s", strerror(errno));
        goto fail_fd;
    }

    char slave[256];
    if (ptsname_r(mfd, slave, sizeof(slave)) != 0) {
        LOGE("ptsname_r: %s", strerror(errno));
        goto fail_fd;
    }

    pid_t pid = fork();
    if (pid < 0) { LOGE("fork: %s", strerror(errno)); goto fail_fd; }

    if (pid == 0) {
        /* ---- 子进程：纯 C，不碰 JNI ---- */
        close(mfd);
        setsid();                       /* 新会话，无控制终端 */

        int sfd = open(slave, O_RDWR);  /* Linux 上自动成为控制终端 */
        if (sfd < 0) _exit(127);
#ifdef TIOCSCTTY
        ioctl(sfd, TIOCSCTTY, 0);
#endif
        struct winsize ws;
        memset(&ws, 0, sizeof(ws));
        ws.ws_row = (unsigned short)(rows > 0 ? rows : 24);
        ws.ws_col = (unsigned short)(cols > 0 ? cols : 80);
        ioctl(sfd, TIOCSWINSZ, &ws);

        struct termios tio;
        if (tcgetattr(sfd, &tio) == 0) {
#ifdef IUTF8
            tio.c_iflag |= IUTF8;       /* 中文输入 / readline 退格正确 */
#endif
            tcsetattr(sfd, TCSANOW, &tio);
        }

        dup2(sfd, STDIN_FILENO);
        dup2(sfd, STDOUT_FILENO);
        dup2(sfd, STDERR_FILENO);
        if (sfd > STDERR_FILENO) close(sfd);

        if (envv) {
            for (char **p = envv; *p; p++) {
                char *eq = strchr(*p, '=');
                if (eq) {
                    *eq = '\0';
                    setenv(*p, eq + 1, 1);
                    *eq = '=';
                }
            }
        }

        execvp(argv[0], argv);
        /* exec 失败才走到这里；随后立刻退出，不再触碰 JVM */
        _exit(127);
    }

    free_carray(argv);
    free_carray(envv);
    return (jlong)((((uint64_t)(uint32_t)mfd) << 32) |
                   (uint32_t)(pid & 0xffffffff));

fail_fd:
    close(mfd);
fail:
    free_carray(argv);
    free_carray(envv);
    return -1;
}

/* ---------- 窗口尺寸变化，通知 vim / less / readline 重排 ---------- */
static jint native_resize(JNIEnv *env, jobject thiz, jint fd, jint rows, jint cols) {
    (void)env; (void)thiz;
    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_row = (unsigned short)rows;
    ws.ws_col = (unsigned short)cols;
    return ioctl(fd, TIOCSWINSZ, &ws);
}

/* ---------- 阻塞等子进程退出；必须在独立线程调用 ---------- */
static jint native_wait_for(JNIEnv *env, jobject thiz, jint pid) {
    (void)env; (void)thiz;
    int status = 0;
    while (waitpid((pid_t)pid, &status, 0) < 0) {
        if (errno != EINTR) return -1;
    }
    if (WIFEXITED(status)) return WEXITSTATUS(status);
    if (WIFSIGNALED(status)) return 128 + WTERMSIG(status);
    return -1;
}

/* ---------- 杀整个会话，避免留下孤儿进程 ---------- */
static void native_kill_group(JNIEnv *env, jobject thiz, jint pid) {
    (void)env; (void)thiz;
    /* 子进程 setsid 后 pid == pgid，负号作用于整个进程组 */
    kill(-(pid_t)pid, SIGKILL);
}

/* ---------- 动态注册，不依赖 JNI 函数名 ---------- */
static JNINativeMethod methods[] = {
    {"createPty", "([Ljava/lang/String;[Ljava/lang/String;II)J", (void *)native_create},
    {"resize",    "(III)I",                                      (void *)native_resize},
    {"waitFor",   "(I)I",                                       (void *)native_wait_for},
    {"killGroup", "(I)V",                                       (void *)native_kill_group},
};

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void)reserved;
    JNIEnv *env = NULL;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;

    jclass cls = (*env)->FindClass(env, "com/yourname/pocketvm/PtyBridge");
    if (!cls) return JNI_ERR;
    if ((*env)->RegisterNatives(env, cls, methods,
                                sizeof(methods) / sizeof(methods[0])) < 0) {
        return JNI_ERR;
    }
    return JNI_VERSION_1_6;
}
