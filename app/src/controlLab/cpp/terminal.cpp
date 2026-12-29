// Only linked into Control Lab. The owner is a foreground, human-operated PTY.
#include <jni.h>
#include <unistd.h>
#include <fcntl.h>
#include <poll.h>
#include <pty.h>
#include <signal.h>
#include <sys/wait.h>
#include <cerrno>
#include <string>
#include <algorithm>

namespace {
constexpr int End = -1;
void stopSession(int fd, int pid) {
    // The child hasn't been reaped. Never signal an unrelated process group.
    const auto foreground = tcgetpgrp(fd);
    if (foreground > 1 && getsid(foreground) == pid) kill(-foreground, SIGHUP);
    if (getpgid(pid) == pid) kill(-pid, SIGHUP);
    close(fd);
    for (int n=0; n<25; ++n) {
        const auto status = waitpid(pid, nullptr, WNOHANG);
        if (status == pid || (status < 0 && errno == ECHILD)) return;
        usleep(10000);
    }
    if (getpgid(pid) == pid) kill(-pid, SIGKILL);
    kill(pid, SIGKILL);
    while (waitpid(pid, nullptr, 0) < 0 && errno == EINTR) {}
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_dev_vklab_lab_AndroidShell_start(JNIEnv* env, jclass, jstring directory, jint cols, jint rows) {
    auto path = env->GetStringUTFChars(directory, nullptr);
    if (!path) return 0;
    std::string home = std::string("HOME=") + path;
    std::string temp = std::string("TMPDIR=") + path;
    const char* args[] = {"sh", "-i", nullptr};
    const char* vars[] = {"PATH=/system/bin", "TERM=dumb", "PS1=", "PS2=> ", home.c_str(), temp.c_str(), nullptr};
    winsize size{static_cast<unsigned short>(rows), static_cast<unsigned short>(cols), 0, 0};
    int master = -1;
    const int child = forkpty(&master, nullptr, nullptr, &size);
    if (child == 0) {
        if (chdir(path)) _exit(126);
        // The editor already echoes submitted lines. Keep canonical input and Ctrl-C.
        termios attr{};
        if (tcgetattr(0, &attr) == 0) {
            attr.c_lflag &= ~ECHO;
            tcsetattr(0, TCSANOW, &attr);
        }
        execve("/system/bin/sh", const_cast<char* const*>(args), const_cast<char* const*>(vars));
        _exit(127);
    }
    env->ReleaseStringUTFChars(directory, path);
    if (child < 0) return 0;
    if (fcntl(master,F_SETFD,FD_CLOEXEC) < 0 || fcntl(master,F_SETFL,O_NONBLOCK) < 0) {
        stopSession(master,child);
        return 0;
    }
    return (static_cast<jlong>(child)<<32) | master;
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_vklab_lab_AndroidShell_receive(JNIEnv* env, jclass, jlong handle, jbyteArray output) {
    pollfd pfd{static_cast<int>(handle),POLLIN,0};
    const auto ready = poll(&pfd,1,60);
    if (!ready || (ready<0 && errno==EINTR)) return 0;
    if (ready<0) return End;
    jbyte data[8192];
    const auto n = read(pfd.fd,data,std::min<jsize>(sizeof data,env->GetArrayLength(output)));
    if (n<0 && (errno==EAGAIN || errno==EINTR)) return 0;
    if (n<=0) return End;
    env->SetByteArrayRegion(output,0,n,data);
    return n;
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_vklab_lab_AndroidShell_send(JNIEnv* env, jclass, jlong handle, jbyteArray input, jint offset) {
    jbyte data[4096];
    const auto length=env->GetArrayLength(input);
    if (offset<0 || offset>=length) return End;
    const auto count=std::min<jsize>(sizeof data,length-offset);
    env->GetByteArrayRegion(input,offset,count,data);
    const auto n=write(static_cast<int>(handle),data,count);
    if (n<0 && (errno==EAGAIN || errno==EINTR)) return 0;
    return n<0 ? End : static_cast<jint>(n);
}

extern "C" JNIEXPORT void JNICALL
Java_dev_vklab_lab_AndroidShell_end(JNIEnv*, jclass, jlong handle) {
    stopSession(static_cast<int>(handle),static_cast<int>(handle>>32));
}
