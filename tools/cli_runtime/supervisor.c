/* Own the lifecycle of a single installed app-server and its children. No shell or model logic. */
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <poll.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <unistd.h>

static volatile sig_atomic_t stopping;
static void stop(int sig) { (void)sig; stopping = 1; }

/* A detached PTY can create a new session. After the leader exits, the subreaper adopts those
 * descendants. Never signal an arbitrary PID. The kernel must confirm a direct, unreaped child
 * of this single-threaded supervisor. No handler or other thread can reap it between calls. */
static void stop_adopted(pid_t candidate) {
    if (candidate <= 1) return;
    siginfo_t state = {0};
    if (waitid(P_PID, candidate, &state, WEXITED | WNOHANG | WNOWAIT) == 0 && !state.si_pid)
        kill(candidate, SIGKILL);
}

static void reap_all(void) {
    for (;;) {
        pid_t pid = waitpid(-1, NULL, WNOHANG);
        if (pid > 0) continue;
        if (pid < 0 && errno == ECHILD) return;
        if (pid < 0 && errno == EINTR) continue;
        char children[96];
        snprintf(children, sizeof(children), "/proc/self/task/%d/children", getpid());
        FILE *list = fopen(children, "re");
        if (list) {
            int child;
            while (fscanf(list, "%d", &child) == 1) stop_adopted(child);
            fclose(list);
        } else {
            /* Some Android kernels omit CONFIG_PROC_CHILDREN. Only use visible numeric directory
             * names as candidates for waitid. Never open a different process's files. If procfs is
             * unavailable retain the lease until the kernel reports ECHILD. */
            DIR *proc = opendir("/proc");
            if (proc) {
                struct dirent *entry;
                while ((entry = readdir(proc))) {
                    char *end = NULL;
                    long n = strtol(entry->d_name, &end, 10);
                    if (!*end && n > 1 && n <= 4194304) stop_adopted((pid_t)n);
                }
                closedir(proc);
            }
        }
        usleep(100000);
    }
}

static int supervise(char **argv) {
    pid_t supervisor = getpid();
    pid_t engine = fork();
    if (engine < 0) return 66;
    if (engine == 0) {
        signal(SIGTERM, SIG_DFL);
        signal(SIGHUP, SIG_DFL);
        if (setpgid(0, 0) || prctl(PR_SET_PDEATHSIG, SIGKILL) || getppid() != supervisor) _exit(67);
        execv(argv[2], argv + 2);
        _exit(68);
    }
    close(1);
    /* Observe pipe hangup without consuming a single byte of the app-server protocol. */
    struct pollfd stdin_watch = { .fd = STDIN_FILENO, .events = 0 };
    siginfo_t info = {0};
    while (!stopping) {
        if (waitid(P_PID, engine, &info, WEXITED | WNOHANG | WNOWAIT) < 0 && errno != EINTR) break;
        if (info.si_pid == engine) break;
        if (poll(&stdin_watch, 1, 50) > 0 && (stdin_watch.revents & (POLLHUP | POLLERR | POLLNVAL))) break;
    }
    /* Do not signal a process group: an app-server may have already moved its jobs into new groups. */
    close(0);
    stop_adopted(engine);
    reap_all();
    return info.si_code == CLD_EXITED ? info.si_status : 69;
}

int main(int argc, char **argv) {
#ifdef VF_DSH
    /* Internal transport probe. Same process ownership as Codex, fixed Node SDK only. */
    if (argc != 10 || strcmp(argv[3], "--no-addons") || strcmp(argv[4], "--permission")) return 64;
    const char *base = strrchr(argv[2], '/');
    if (!base || strcmp(base, "/libvfnode.so") || access(argv[2], W_OK) == 0) return 64;
#else
    if (argc < 5 || strcmp(argv[3], "app-server") || strcmp(argv[4], "--listen")) return 64;
    const char *base = strrchr(argv[2], '/');
    if (!base || strcmp(base, "/libcodex.so") || access(argv[2], W_OK) == 0) return 64;
#endif
    pid_t owner = (pid_t)strtol(argv[1], NULL, 10);
    struct sigaction action = {0};
    action.sa_handler = stop;
    sigemptyset(&action.sa_mask);
    signal(SIGCHLD, SIG_DFL);
    if (sigaction(SIGTERM, &action, NULL) || sigaction(SIGHUP, &action, NULL) ||
        prctl(PR_SET_CHILD_SUBREAPER, 1, 0, 0, 0) || prctl(PR_SET_PDEATHSIG, SIGTERM) ||
        owner <= 1 || getppid() != owner) return 65;

    const char *epoch = getenv("VF_BOOT");
    if (!epoch || !*epoch || strlen(epoch) > 10 || strspn(epoch, "0123456789") != strlen(epoch)) return 70;
    char marker[40];
    snprintf(marker, sizeof(marker), "vf-active.%s", epoch);
    unsetenv("VF_BOOT");
    /* The CWD is always no_backup/vf-runtime-1/scope-<hash>/project. Pin the parent directory
     * before the editor can atomically replace the project tree. */
    int root = open("../../..", O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    if (root < 0) return 71;
    int fd = openat(root, marker, O_CREAT | O_EXCL | O_WRONLY | O_CLOEXEC | O_NOFOLLOW, 0600);
    if (fd < 0) return 72;
    int result = supervise(argv);
    struct stat original, current;
    if (fstat(fd, &original) == 0 && fstatat(root, marker, &current, AT_SYMLINK_NOFOLLOW) == 0 &&
        original.st_ino == current.st_ino && original.st_dev == current.st_dev)
        unlinkat(root, marker, 0);
    close(fd);
    close(root);
    return result;
}
