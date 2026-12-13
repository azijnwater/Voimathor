// Clean-room native root helper daemon for Voimathor (AYN Thor, Android 13 / API 33).
// Compiled as a C++17 PIE executable packaged as libvoima_panel_daemon.so.

#include <android/log.h>
#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <poll.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/eventfd.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/system_properties.h>
#include <sys/types.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <condition_variable>
#include <deque>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

namespace {

constexpr const char* kLogTag = "VoimaPanelDaemon";
constexpr const char* kSocketName = "voima_panel_helper_v1";
constexpr int32_t kProtocolVersion = 1;
constexpr size_t kHeaderSize = 12;
constexpr uint32_t kMaxPayloadBytes = 256 * 1024;
constexpr size_t kMaxReadFileBytes = 64 * 1024;
constexpr const char* kWakeLockTag = "voima_stock_bcast";
constexpr const char* kAllowedWritableProp = "sys.temp.disabled.touch";

constexpr uint32_t kOpPing = 1;
constexpr uint32_t kOpRegisterClient = 2;
constexpr uint32_t kOpUpdateWatchdogState = 3;
constexpr uint32_t kOpSetDeviceInteractive = 4;
constexpr uint32_t kOpReadFile = 5;
constexpr uint32_t kOpGetSystemProp = 6;
constexpr uint32_t kOpSetSystemProp = 7;
constexpr uint32_t kOpPutSystemSetting = 8;
constexpr uint32_t kOpSetStockSuppressionActive = 9;
constexpr uint32_t kOpIsStockAssistantActive = 10;
constexpr uint32_t kOpSuppressStockAssistant = 11;
constexpr uint32_t kOpSetStockFrozenForBroadcast = 12;
constexpr uint32_t kOpForceStopPackage = 13;
constexpr uint32_t kOpLockScreen = 14;
constexpr uint32_t kOpGetSfFlips = 15;
constexpr uint32_t kOpGetDiagnostics = 16;
constexpr uint32_t kOpShutdown = 17;
constexpr uint32_t kOpResumeStockAssistant = 18;

constexpr int32_t kStatusOk = 0;
constexpr int32_t kStatusBadRequest = -1;
constexpr int32_t kStatusForbidden = -2;
constexpr int32_t kStatusUnknownOp = -3;
constexpr int32_t kStatusIoError = -4;

constexpr int64_t kOrphanExitMs = 15'000;
constexpr int64_t kRestartGraceMs = 3'000;
constexpr int64_t kRapidCrashUptimeMs = 3'000;
constexpr int kRapidCrashLimit = 8;
constexpr int kUnregisteredRespawnLimit = 6;
constexpr int64_t kInteractiveRespawnIntervalMs = 1'500;
constexpr int64_t kSleepWindowMs = 10 * 60 * 1000LL;
constexpr int kSleepMaxRespawnsPerWindow = 5;
constexpr int64_t kSleepBackoffMs[] = {5'000, 15'000, 30'000, 60'000};
constexpr int64_t kBroadcastSafetyRefreezeMs = 350;
constexpr int64_t kStockMonitorIntervalMs = 5'000;
constexpr int64_t kEscapeBackoffMs[] = {3'000, 3'000, 15'000, 60'000, 300'000};
constexpr int64_t kEscapeResetMs = 60'000;

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, kLogTag, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, kLogTag, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, kLogTag, __VA_ARGS__)

int64_t nowMonotonicMs() {
    struct timespec ts {};
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return static_cast<int64_t>(ts.tv_sec) * 1000LL + static_cast<int64_t>(ts.tv_nsec) / 1'000'000LL;
}

void sleepMs(int64_t ms) {
    if (ms <= 0) return;
    struct timespec req {};
    req.tv_sec = ms / 1000;
    req.tv_nsec = (ms % 1000) * 1'000'000LL;
    while (nanosleep(&req, &req) == -1 && errno == EINTR) {}
}

std::string trimString(const std::string& s) {
    size_t start = 0;
    while (start < s.size() && isspace(static_cast<unsigned char>(s[start]))) ++start;
    size_t end = s.size();
    while (end > start && isspace(static_cast<unsigned char>(s[end - 1]))) --end;
    return s.substr(start, end - start);
}

bool isValidPackageName(const std::string& pkg) {
    if (pkg.empty() || pkg.size() > 128) return false;
    int segments = 0;
    size_t i = 0;
    while (i < pkg.size()) {
        if (!isalpha(static_cast<unsigned char>(pkg[i]))) return false;
        ++i;
        while (i < pkg.size() && pkg[i] != '.') {
            unsigned char c = static_cast<unsigned char>(pkg[i]);
            if (!(isalnum(c) || c == '_')) return false;
            ++i;
        }
        ++segments;
        if (i < pkg.size()) {
            if (pkg[i] != '.') return false;
            ++i;
            if (i == pkg.size()) return false;
        }
    }
    return segments >= 2;
}

bool isValidSettingNamespace(const std::string& ns) {
    return ns == "system" || ns == "secure" || ns == "global";
}

bool isValidSettingKey(const std::string& key) {
    if (key.empty() || key.size() > 128) return false;
    for (unsigned char c : key) {
        if (!(isalnum(c) || c == '_' || c == '.' || c == ':' || c == '-')) {
            return false;
        }
    }
    return true;
}

// Focus lock is reset only when a successful read returned exactly a single-screen mode (1 or 2).
// Errors, timeouts, and any other output preserve the owner's focus-lock choice.
bool shouldResetFocusLockOnRestore(bool readSucceeded, const std::string& rawDisplayMode) {
    if (!readSucceeded) return false;
    std::string trimmed = trimString(rawDisplayMode);
    return trimmed == "1" || trimmed == "2";
}

// Little-endian wire encoding helpers.
void appendU32(std::vector<uint8_t>& out, uint32_t v) {
    out.push_back(static_cast<uint8_t>(v & 0xFF));
    out.push_back(static_cast<uint8_t>((v >> 8) & 0xFF));
    out.push_back(static_cast<uint8_t>((v >> 16) & 0xFF));
    out.push_back(static_cast<uint8_t>((v >> 24) & 0xFF));
}

void appendI32(std::vector<uint8_t>& out, int32_t v) {
    appendU32(out, static_cast<uint32_t>(v));
}

void appendU8(std::vector<uint8_t>& out, uint8_t v) {
    out.push_back(v);
}

void appendString(std::vector<uint8_t>& out, const std::string& s) {
    appendI32(out, static_cast<int32_t>(s.size()));
    out.insert(out.end(), s.begin(), s.end());
}

uint32_t readU32(const uint8_t* p) {
    return static_cast<uint32_t>(p[0]) |
           (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16) |
           (static_cast<uint32_t>(p[3]) << 24);
}

struct PayloadReader {
    const uint8_t* data;
    size_t size;
    size_t pos = 0;

    bool readU8(uint8_t& out) {
        if (pos + 1 > size) return false;
        out = data[pos++];
        return true;
    }

    bool readBool(bool& out) {
        uint8_t v = 0;
        if (!readU8(v)) return false;
        out = (v != 0);
        return true;
    }

    bool readI32(int32_t& out) {
        if (pos + 4 > size) return false;
        out = static_cast<int32_t>(readU32(data + pos));
        pos += 4;
        return true;
    }

    bool readString(std::string& out) {
        int32_t len = 0;
        if (!readI32(len) || len < 0) return false;
        if (pos + static_cast<size_t>(len) > size) return false;
        out.assign(reinterpret_cast<const char*>(data + pos), static_cast<size_t>(len));
        pos += static_cast<size_t>(len);
        return true;
    }
};

bool writeExact(int fd, const uint8_t* buf, size_t len, int timeoutMs) {
    size_t written = 0;
    int64_t deadline = nowMonotonicMs() + timeoutMs;
    while (written < len) {
        ssize_t n = send(fd, buf + written, len - written, MSG_NOSIGNAL);
        if (n > 0) {
            written += static_cast<size_t>(n);
            continue;
        }
        if (n < 0 && errno == EINTR) continue;
        if (n < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) {
            int64_t rem = deadline - nowMonotonicMs();
            if (rem <= 0) return false;
            struct pollfd pfd {fd, POLLOUT, 0};
            int r = poll(&pfd, 1, static_cast<int>(rem));
            if (r <= 0) return false;
            continue;
        }
        return false;
    }
    return true;
}

bool readExact(int fd, uint8_t* buf, size_t len, int timeoutMs) {
    size_t got = 0;
    int64_t deadline = nowMonotonicMs() + timeoutMs;
    while (got < len) {
        ssize_t n = recv(fd, buf + got, len - got, 0);
        if (n > 0) {
            got += static_cast<size_t>(n);
            continue;
        }
        if (n == 0) return false;
        if (errno == EINTR) continue;
        if (errno == EAGAIN || errno == EWOULDBLOCK) {
            int64_t rem = deadline - nowMonotonicMs();
            if (rem <= 0) return false;
            struct pollfd pfd {fd, POLLIN, 0};
            int r = poll(&pfd, 1, static_cast<int>(rem));
            if (r <= 0) return false;
            continue;
        }
        return false;
    }
    return true;
}

bool sendResponse(int fd, uint32_t reqId, int32_t status, const std::vector<uint8_t>& payload) {
    if (payload.size() > kMaxPayloadBytes) return false;
    std::vector<uint8_t> frame;
    frame.reserve(kHeaderSize + payload.size());
    appendU32(frame, reqId);
    appendI32(frame, status);
    appendU32(frame, static_cast<uint32_t>(payload.size()));
    frame.insert(frame.end(), payload.begin(), payload.end());
    return writeExact(fd, frame.data(), frame.size(), 3'000);
}

struct CommandResult {
    bool completed = false;
    int exitCode = -1;
    std::string output;
};

// Fork/execv helper with timeout and stdout capture; never invokes a shell.
CommandResult runCommand(const std::vector<std::string>& argv, int timeoutMs) {
    CommandResult res;
    if (argv.empty()) return res;

    int pipefd[2] = {-1, -1};
    if (pipe2(pipefd, O_CLOEXEC) != 0) return res;

    pid_t pid = fork();
    if (pid < 0) {
        close(pipefd[0]);
        close(pipefd[1]);
        return res;
    }
    if (pid == 0) {
        int devNull = open("/dev/null", O_RDONLY);
        if (devNull >= 0) {
            dup2(devNull, STDIN_FILENO);
            close(devNull);
        }
        dup2(pipefd[1], STDOUT_FILENO);
        dup2(pipefd[1], STDERR_FILENO);
        close(pipefd[0]);
        close(pipefd[1]);

        std::vector<char*> cargs;
        cargs.reserve(argv.size() + 1);
        for (const auto& arg : argv) {
            cargs.push_back(const_cast<char*>(arg.c_str()));
        }
        cargs.push_back(nullptr);
        execv(cargs[0], cargs.data());
        _exit(127);
    }

    close(pipefd[1]);
    int flags = fcntl(pipefd[0], F_GETFL, 0);
    if (flags >= 0) fcntl(pipefd[0], F_SETFL, flags | O_NONBLOCK);

    int64_t deadline = nowMonotonicMs() + timeoutMs;
    char buf[2048];
    bool pipeOpen = true;
    int wstatus = 0;
    bool reaped = false;

    while (true) {
        if (pipeOpen) {
            int64_t rem = deadline - nowMonotonicMs();
            int waitMs = rem > 0 ? static_cast<int>(std::min<int64_t>(rem, 100)) : 0;
            struct pollfd pfd {pipefd[0], POLLIN, 0};
            int pr = poll(&pfd, 1, waitMs);
            if (pr > 0) {
                while (true) {
                    ssize_t n = read(pipefd[0], buf, sizeof(buf));
                    if (n > 0) {
                        if (res.output.size() < 256 * 1024) {
                            res.output.append(buf, static_cast<size_t>(n));
                        }
                    } else if (n == 0) {
                        pipeOpen = false;
                        break;
                    } else {
                        if (errno == EINTR) continue;
                        break;
                    }
                }
            }
        }

        if (!reaped) {
            pid_t wp = waitpid(pid, &wstatus, WNOHANG);
            if (wp == pid) {
                reaped = true;
            }
        }

        if (reaped && !pipeOpen) {
            res.completed = true;
            res.exitCode = WIFEXITED(wstatus) ? WEXITSTATUS(wstatus) : -1;
            break;
        }

        if (nowMonotonicMs() >= deadline) {
            if (!reaped) {
                kill(pid, SIGKILL);
                waitpid(pid, &wstatus, 0);
            }
            break;
        }

        if (!pipeOpen && !reaped) {
            sleepMs(20);
        }
    }

    close(pipefd[0]);
    return res;
}

bool writeTextFile(const char* path, const std::string& content) {
    int fd = open(path, O_WRONLY | O_CLOEXEC);
    if (fd < 0) return false;
    ssize_t n = write(fd, content.data(), content.size());
    close(fd);
    return n == static_cast<ssize_t>(content.size());
}

bool readSmallFile(const std::string& path, std::string& out, size_t maxBytes) {
    int fd = open(path.c_str(), O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    out.clear();
    char buf[4096];
    while (out.size() < maxBytes) {
        size_t toRead = std::min(sizeof(buf), maxBytes - out.size());
        ssize_t n = read(fd, buf, toRead);
        if (n > 0) {
            out.append(buf, static_cast<size_t>(n));
        } else if (n == 0) {
            break;
        } else if (errno == EINTR) {
            continue;
        } else {
            close(fd);
            return false;
        }
    }
    close(fd);
    return true;
}

uid_t lookupPackageUid(const std::string& pkg) {
    std::string content;
    if (!readSmallFile("/data/system/packages.list", content, 512 * 1024)) {
        return 0;
    }
    size_t pos = 0;
    while (pos < content.size()) {
        size_t nl = content.find('\n', pos);
        if (nl == std::string::npos) nl = content.size();
        std::string line = content.substr(pos, nl - pos);
        pos = nl + 1;
        if (line.size() > pkg.size() + 1 &&
            line.compare(0, pkg.size(), pkg) == 0 &&
            line[pkg.size()] == ' ') {
            unsigned long uid = strtoul(line.c_str() + pkg.size() + 1, nullptr, 10);
            if (uid > 0 && uid <= UINT_MAX) {
                return static_cast<uid_t>(uid);
            }
        }
    }
    return 0;
}

std::string readProcCmdline(pid_t pid) {
    std::string raw;
    if (!readSmallFile("/proc/" + std::to_string(pid) + "/cmdline", raw, 512)) {
        return {};
    }
    size_t nul = raw.find('\0');
    if (nul != std::string::npos) raw.resize(nul);
    return raw;
}

char readProcState(pid_t pid) {
    std::string statStr;
    if (!readSmallFile("/proc/" + std::to_string(pid) + "/stat", statStr, 1024)) {
        return '\0';
    }
    size_t rparen = statStr.rfind(')');
    if (rparen == std::string::npos || rparen + 2 >= statStr.size()) {
        return '\0';
    }
    return statStr[rparen + 2];
}

std::vector<pid_t> findPidsByCmdline(const std::string& target) {
    std::vector<pid_t> pids;
    DIR* dir = opendir("/proc");
    if (!dir) return pids;
    struct dirent* ent = nullptr;
    while ((ent = readdir(dir)) != nullptr) {
        if (!isdigit(static_cast<unsigned char>(ent->d_name[0]))) continue;
        pid_t pid = static_cast<pid_t>(atoi(ent->d_name));
        if (pid <= 1) continue;
        if (readProcCmdline(pid) == target) {
            pids.push_back(pid);
        }
    }
    closedir(dir);
    return pids;
}

bool isTccServicesRunning(const std::string& stockPkg) {
    auto res = runCommand({"/system/bin/dumpsys", "activity", "services", stockPkg}, 4'000);
    if (!res.completed) return false;
    return res.output.find("TccServices") != std::string::npos &&
           res.output.find("ServiceRecord") != std::string::npos;
}

int32_t parseSurfaceFlingerFlips(const std::string& output) {
    size_t pos = output.find("Parcel(");
    if (pos == std::string::npos) return -1;
    pos += 7;
    while (pos < output.size() && isspace(static_cast<unsigned char>(output[pos]))) ++pos;
    size_t start = pos;
    while (pos < output.size() && isxdigit(static_cast<unsigned char>(output[pos]))) ++pos;
    if (pos == start || pos - start > 8) return -1;
    std::string hex = output.substr(start, pos - start);
    unsigned long val = strtoul(hex.c_str(), nullptr, 16);
    return static_cast<int32_t>(val);
}

struct DaemonContext;
bool suppressStockAssistant(DaemonContext& ctx, uint64_t epoch);
bool resumeStockAssistant(DaemonContext& ctx);
void performStockRestore(DaemonContext& ctx, const char* reason);
bool isStockTccServicesRunning(DaemonContext& ctx);

struct DaemonContext {
    // Stock operations run by the stock worker; a host test swaps them for fakes.
    bool (*suppressOp)(DaemonContext&, uint64_t) = suppressStockAssistant;
    bool (*resumeOp)(DaemonContext&) = resumeStockAssistant;
    void (*restoreOp)(DaemonContext&, const char*) = performStockRestore;
    bool (*tccRunningOp)(DaemonContext&) = isStockTccServicesRunning;

    std::string appPkg = "fi.voima.thor";
    std::string stockPkg = "com.odin.dualscreen.assistant";
    std::string serviceComponent = "fi.voima.thor/fi.voima.thor.panel.service.PanelService";
    std::string startAction = "fi.voima.thor.panel.action.START";
    uid_t allowedAppUid = 0;

    int wakeFd = -1;
    std::atomic<bool> shutdownRequested{false};

    std::mutex mu;
    int controlFd = -1;
    bool everRegistered = false;
    int64_t startedAtMs = 0;
    int64_t connectedAtMs = 0;
    int64_t disconnectedAtMs = 0;

    bool replaceStockPreferred = true;
    bool osThemeActive = false;
    bool interactive = true;
    bool suppressionActive = false;

    pid_t cachedStockPid = -1;
    bool broadcastThawed = false;
    int64_t broadcastRefreezeAtMs = 0;

    int rapidCrashCount = 0;
    int unregisteredRespawnAttempts = 0;
    int64_t nextRespawnAtMs = 0;
    int sleepBackoffIndex = 0;
    bool sleepRespawnPaused = false;
    std::deque<int64_t> sleepRespawnTimestamps;

    int64_t nextStockCheckAtMs = 0;
    int escapeBackoffIndex = 0;
    int64_t lastEscapeAtMs = 0;

    // Bumped on every registration so a stale event for a replaced control socket is ignored.
    uint64_t controlGeneration = 0;

    // Single serialized owner of every stock suppress / resume / restore (guarded by mu, signalled on cv).
    // The worker blocks on cv while idle, so it adds no wakeups. Requests coalesce: one pending flag or
    // generation per kind, never a queue that grows.
    std::condition_variable cv;
    uint64_t suppressRequested = 0;
    uint64_t suppressDone = 0;
    bool suppressResult = false;
    uint64_t resumeRequested = 0;
    uint64_t resumeDone = 0;
    bool resumeResult = false;
    bool verifyRequested = false;
    bool restoreRequested = false;
    bool restoreDone = false;
    std::string restoreReason;
    bool stockWorkerStop = false;
    // Bumped when a resume or restore is requested; an in-flight suppress attempt compares it before
    // every kill / SIGSTOP and stops early, so it can never undo the newer request.
    std::atomic<uint64_t> stockEpoch{0};
    // Detached request threads still holding a reference to this context.
    int activeRequestThreads = 0;

    void wakeLoop() const {
        if (wakeFd >= 0) {
            uint64_t one = 1;
            ssize_t ignored = write(wakeFd, &one, sizeof(one));
            (void)ignored;
        }
    }
};

void releaseBroadcastWakeLock() {
    writeTextFile("/sys/power/wake_unlock", kWakeLockTag);
}

void acquireBroadcastWakeLock() {
    writeTextFile("/sys/power/wake_lock", std::string(kWakeLockTag) + " 1500000000");
}

void reenableStockOnDisk(const std::string& stockPkg) {
    runCommand({"/system/bin/pm", "enable", stockPkg}, 3'000);
    runCommand({"/system/bin/pm", "enable", stockPkg + "/.services.TccServices"}, 3'000);
    runCommand({"/system/bin/pm", "enable", stockPkg + "/.receivers.BootBroadcastReceiver"}, 3'000);
}

// One suppression attempt. Returns early, without killing or stopping anything further, once a newer
// resume or restore bumps ctx.stockEpoch. The package and components are always re-enabled on disk.
bool suppressStockAssistantOnce(DaemonContext& ctx, uint64_t epoch) {
    auto cancelled = [&ctx, epoch]() { return ctx.stockEpoch.load() != epoch; };
    std::string stockPkg;
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        stockPkg = ctx.stockPkg;
    }
    if (cancelled()) return false;

    runCommand({"/system/bin/am", "stopservice", "-n", stockPkg + "/.services.TccServices"}, 3'000);
    runCommand({"/system/bin/pm", "disable", stockPkg + "/.services.TccServices"}, 3'000);
    runCommand({"/system/bin/pm", "enable", stockPkg}, 3'000);

    pid_t newPid = -1;
    if (!cancelled()) {
        auto oldPids = findPidsByCmdline(stockPkg);
        for (pid_t p : oldPids) {
            kill(p, SIGKILL);
        }

        // Poll /proc up to 2.5 s (80 ms interval, max 40 polls) for AMS to respawn the persistent process.
        for (int i = 0; i < 40 && newPid <= 0 && !cancelled(); ++i) {
            auto pids = findPidsByCmdline(stockPkg);
            for (pid_t p : pids) {
                bool wasOld = std::find(oldPids.begin(), oldPids.end(), p) != oldPids.end();
                if (!wasOld) {
                    newPid = p;
                    break;
                }
            }
            if (newPid <= 0) sleepMs(80);
        }
    }

    bool stopped = false;
    if (newPid > 0 && !cancelled()) {
        // Wait for Application.onCreate() to finish registering its dynamic receiver.
        std::string marker = " " + std::to_string(newPid) + " " + stockPkg + "/";
        bool receiverReady = false;
        bool dumpsysOk = true;
        for (int i = 0; i < 40 && !cancelled(); ++i) {
            auto res = runCommand({"/system/bin/dumpsys", "activity", "broadcasts"}, 2'000);
            if (!res.completed) {
                dumpsysOk = false;
                break;
            }
            if (res.output.find(marker) != std::string::npos) {
                receiverReady = true;
                break;
            }
            sleepMs(80);
        }
        sleepMs(receiverReady ? 200 : (dumpsysOk ? 350 : 600));
        if (!cancelled()) {
            kill(newPid, SIGSTOP);
            stopped = true;
        }
    }

    // Always re-enable package & components on disk.
    reenableStockOnDisk(stockPkg);

    if (!stopped) return false;
    if (cancelled()) {
        // A resume or restore arrived after the stop; it runs next on this worker and continues or
        // kills the stopped process. Never report this attempt as a success.
        return false;
    }
    sleepMs(50);
    auto currentPids = findPidsByCmdline(stockPkg);
    if (currentPids.size() == 1 && currentPids[0] == newPid &&
        readProcState(newPid) == 'T' &&
        !isTccServicesRunning(stockPkg)) {
        std::lock_guard<std::mutex> lock(ctx.mu);
        ctx.cachedStockPid = newPid;
        ctx.broadcastThawed = false;
        ctx.broadcastRefreezeAtMs = 0;
        return true;
    }
    return false;
}

bool suppressStockAssistant(DaemonContext& ctx, uint64_t epoch) {
    for (int attempt = 0; attempt < 2; ++attempt) {
        if (ctx.stockEpoch.load() != epoch) {
            LOGI("Stock suppression cancelled by a newer resume/restore");
            return false;
        }
        if (suppressStockAssistantOnce(ctx, epoch)) {
            LOGI("Stock assistant suppressed cleanly on attempt %d", attempt + 1);
            return true;
        }
        LOGW("Stock assistant suppression attempt %d did not verify", attempt + 1);
    }
    return false;
}

// Hands the stock assistant back: continue any stopped process, re-enable it on disk, start
// TccServices, and report whether TccServices is verifiably running.
bool resumeStockAssistant(DaemonContext& ctx) {
    std::string stockPkg;
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        stockPkg = ctx.stockPkg;
        ctx.broadcastThawed = false;
        ctx.broadcastRefreezeAtMs = 0;
    }
    releaseBroadcastWakeLock();
    reenableStockOnDisk(stockPkg);
    for (pid_t p : findPidsByCmdline(stockPkg)) {
        kill(p, SIGCONT);
    }
    runCommand({"/system/bin/am", "startservice", "-n", stockPkg + "/.services.TccServices"}, 3'000);
    for (int i = 0; i < 6; ++i) {
        if (isTccServicesRunning(stockPkg)) {
            LOGI("Stock assistant resumed; TccServices running");
            return true;
        }
        sleepMs(300);
    }
    LOGW("Stock assistant resume did not verify TccServices");
    return false;
}

// Fire-and-forget requests to the stock worker. Callers hold no lock.
void requestStockSuppress(DaemonContext& ctx) {
    std::lock_guard<std::mutex> lock(ctx.mu);
    ctx.suppressRequested++;
    ctx.cv.notify_all();
}

void requestStockVerify(DaemonContext& ctx) {
    std::lock_guard<std::mutex> lock(ctx.mu);
    ctx.verifyRequested = true;
    ctx.cv.notify_all();
}

uint64_t requestStockResume(DaemonContext& ctx) {
    std::lock_guard<std::mutex> lock(ctx.mu);
    ctx.stockEpoch.fetch_add(1);
    ctx.cv.notify_all();
    return ++ctx.resumeRequested;
}

void requestStockRestore(DaemonContext& ctx, const char* reason) {
    std::lock_guard<std::mutex> lock(ctx.mu);
    if (ctx.restoreRequested) return;
    ctx.restoreRequested = true;
    ctx.restoreReason = reason;
    ctx.stockEpoch.fetch_add(1);
    ctx.cv.notify_all();
}

// Blocking variants for request threads; they return the worker's verified result, or false once the
// worker is stopping (a request that arrives after it has exited must not wait forever).
bool suppressStockAndWait(DaemonContext& ctx) {
    std::unique_lock<std::mutex> lock(ctx.mu);
    uint64_t gen = ++ctx.suppressRequested;
    ctx.cv.notify_all();
    ctx.cv.wait(lock, [&ctx, gen]() { return ctx.suppressDone >= gen || ctx.stockWorkerStop; });
    return ctx.suppressDone >= gen && ctx.suppressResult;
}

bool resumeStockAndWait(DaemonContext& ctx) {
    uint64_t gen = requestStockResume(ctx);
    std::unique_lock<std::mutex> lock(ctx.mu);
    ctx.cv.wait(lock, [&ctx, gen]() { return ctx.resumeDone >= gen || ctx.stockWorkerStop; });
    return ctx.resumeDone >= gen && ctx.resumeResult;
}

bool isStockAssistantActive(DaemonContext& ctx) {
    std::string stockPkg;
    pid_t cachedPid = -1;
    bool thawed = false;
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        stockPkg = ctx.stockPkg;
        cachedPid = ctx.cachedStockPid;
        thawed = ctx.broadcastThawed;
    }
    if (thawed) return false;
    if (isTccServicesRunning(stockPkg)) return true;

    auto pids = findPidsByCmdline(stockPkg);
    if (pids.empty()) return false;
    for (pid_t p : pids) {
        if (readProcState(p) != 'T') {
            return true;
        }
    }
    if (cachedPid <= 0 && !pids.empty()) {
        std::lock_guard<std::mutex> lock(ctx.mu);
        ctx.cachedStockPid = pids[0];
    }
    return false;
}

// Fast path for the Android 13 ordered-broadcast dance: only a signal and the wake lock change here.
// Any slower verification is handed to the stock worker so the reply stays well inside the 3 s
// control timeout.
bool setStockFrozenForBroadcast(DaemonContext& ctx, bool frozen) {
    std::string stockPkg;
    pid_t targetPid = -1;
    bool suppressionOn = false;
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        stockPkg = ctx.stockPkg;
        targetPid = ctx.cachedStockPid;
        suppressionOn = ctx.suppressionActive;
    }
    if (targetPid <= 0 || readProcCmdline(targetPid) != stockPkg) {
        auto pids = findPidsByCmdline(stockPkg);
        if (!pids.empty()) {
            targetPid = pids[0];
            std::lock_guard<std::mutex> lock(ctx.mu);
            ctx.cachedStockPid = targetPid;
        } else {
            targetPid = -1;
        }
    }

    if (!frozen) {
        // Thaw for Android 13 ordered broadcast delivery.
        acquireBroadcastWakeLock();
        if (targetPid > 0) {
            kill(targetPid, SIGCONT);
        }
        {
            std::lock_guard<std::mutex> lock(ctx.mu);
            ctx.broadcastThawed = true;
            ctx.broadcastRefreezeAtMs = nowMonotonicMs() + kBroadcastSafetyRefreezeMs;
        }
        ctx.wakeLoop();
        return true;
    }
    // Refreeze immediately after low-priority receiver or safety timer.
    if (targetPid > 0) {
        kill(targetPid, SIGSTOP);
    }
    releaseBroadcastWakeLock();
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        ctx.broadcastThawed = false;
        ctx.broadcastRefreezeAtMs = 0;
    }
    ctx.wakeLoop();
    // TccServices may have restarted while thawed; the worker checks and re-suppresses if needed.
    if (suppressionOn) requestStockVerify(ctx);
    return true;
}

bool isPackageInstalledAndEnabled(const std::string& appPkg) {
    auto res = runCommand({"/system/bin/pm", "list", "packages", "-e", appPkg}, 3'000);
    if (!res.completed) return true; // Fail open on transient pm timeout
    std::string needle = "package:" + appPkg;
    size_t pos = 0;
    while ((pos = res.output.find(needle, pos)) != std::string::npos) {
        size_t end = pos + needle.size();
        if (end == res.output.size() || res.output[end] == '\n' || res.output[end] == '\r') {
            return true;
        }
        pos = end;
    }
    return false;
}

void performStockRestore(DaemonContext& ctx, const char* reason) {
    std::string stockPkg;
    bool replacePreferred = true;
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        stockPkg = ctx.stockPkg;
        replacePreferred = ctx.replaceStockPreferred;
        ctx.broadcastThawed = false;
        ctx.broadcastRefreezeAtMs = 0;
        ctx.suppressionActive = false;
    }
    LOGW("Executing ordered stock-restore checklist (reason=%s)", reason);

    // Step 1: Cancel broadcast safety timer & release wakelock.
    releaseBroadcastWakeLock();

    // Steps 2 & 3: Worker overlays & brightness are restored by the Java worker on client death.

    // Step 4: Read dual_screen_display_mode first, then write "0" (Dual-Screen).
    auto modeRes = runCommand({"/system/bin/settings", "get", "system", "dual_screen_display_mode"}, 3'000);
    bool modeReadOk = modeRes.completed && modeRes.exitCode == 0;
    std::string preRestoreMode = trimString(modeRes.output);
    runCommand({"/system/bin/settings", "put", "system", "dual_screen_display_mode", "0"}, 3'000);

    // Step 5 (Voimathor focus-lock fix): Reset focus-lock ONLY when pre-restore mode was single-screen.
    if (shouldResetFocusLockOnRestore(modeReadOk, preRestoreMode)) {
        LOGI("Pre-restore mode was single-screen (%s); resetting focus lock", preRestoreMode.c_str());
        runCommand({"/system/bin/settings", "put", "system", "enable_system_key_focus_lock", "0"}, 3'000);
        runCommand({"/system/bin/settings", "put", "system", "screen_focus_lock", "0"}, 3'000);
    } else {
        LOGI("Pre-restore mode was not single-screen (ok=%d, %s); preserving focus lock",
             modeReadOk ? 1 : 0, preRestoreMode.c_str());
    }

    // Step 6: Restore touch input.
    runCommand({"/system/bin/setprop", kAllowedWritableProp, "0,0"}, 2'000);

    // Step 7: OS theme overlay dropped in Voimathor.

    // Step 8: Re-enable stock AYN assistant on disk, kill stopped/suppressed PID if present, and start TccServices.
    reenableStockOnDisk(stockPkg);
    auto pids = findPidsByCmdline(stockPkg);
    bool killedAny = false;
    for (pid_t p : pids) {
        if (replacePreferred || readProcState(p) == 'T') {
            kill(p, SIGKILL);
            killedAny = true;
        }
    }
    if (killedAny) {
        sleepMs(300);
    }
    runCommand({"/system/bin/am", "startservice", "-n", stockPkg + "/.services.TccServices"}, 3'000);
}

bool isStockTccServicesRunning(DaemonContext& ctx) {
    std::string stockPkg;
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        stockPkg = ctx.stockPkg;
    }
    return isTccServicesRunning(stockPkg);
}

// The single serialized owner of stock suppress / verify / resume / restore. Priority is
// restore > resume > suppress > verify, and each request kind coalesces. Blocks on ctx.cv while idle.
void runStockWorker(DaemonContext& ctx) {
    std::unique_lock<std::mutex> lock(ctx.mu);
    while (true) {
        ctx.cv.wait(lock, [&ctx]() {
            return ctx.stockWorkerStop ||
                   (ctx.restoreRequested && !ctx.restoreDone) ||
                   ctx.resumeRequested > ctx.resumeDone ||
                   ctx.suppressRequested > ctx.suppressDone ||
                   ctx.verifyRequested;
        });

        if (ctx.restoreRequested && !ctx.restoreDone) {
            std::string reason = ctx.restoreReason;
            lock.unlock();
            ctx.restoreOp(ctx, reason.c_str());
            lock.lock();
            ctx.restoreDone = true;
            ctx.shutdownRequested.store(true);
            ctx.wakeLoop();
        }

        if (ctx.restoreDone || ctx.stockWorkerStop) {
            // Stock now belongs to the system (or the daemon is exiting): refuse anything still pending.
            ctx.suppressDone = ctx.suppressRequested;
            ctx.suppressResult = false;
            ctx.resumeDone = ctx.resumeRequested;
            ctx.resumeResult = ctx.restoreDone;
            ctx.verifyRequested = false;
            ctx.cv.notify_all();
            if (ctx.stockWorkerStop) return;
            continue;
        }

        if (ctx.resumeRequested > ctx.resumeDone) {
            uint64_t target = ctx.resumeRequested;
            lock.unlock();
            bool ok = ctx.resumeOp(ctx);
            lock.lock();
            ctx.resumeDone = std::max(ctx.resumeDone, target);
            ctx.resumeResult = ok;
            ctx.cv.notify_all();
            continue;
        }

        if (ctx.suppressRequested > ctx.suppressDone) {
            uint64_t target = ctx.suppressRequested;
            uint64_t epoch = ctx.stockEpoch.load();
            bool allowed = ctx.suppressionActive && ctx.replaceStockPreferred;
            ctx.verifyRequested = false;  // A full suppression covers a pending verify.
            lock.unlock();
            bool ok = allowed && ctx.suppressOp(ctx, epoch);
            if (!allowed) LOGI("Stock suppression skipped: suppression is off");
            lock.lock();
            ctx.suppressDone = std::max(ctx.suppressDone, target);
            ctx.suppressResult = ok;
            ctx.cv.notify_all();
            continue;
        }

        if (ctx.verifyRequested) {
            ctx.verifyRequested = false;
            uint64_t epoch = ctx.stockEpoch.load();
            bool allowed = ctx.suppressionActive && ctx.replaceStockPreferred && !ctx.broadcastThawed;
            lock.unlock();
            if (allowed && ctx.tccRunningOp(ctx)) {
                LOGW("TccServices reappeared after broadcast refreeze; re-suppressing");
                ctx.suppressOp(ctx, epoch);
            }
            lock.lock();
        }
    }
}

void attemptRespawn(const DaemonContext& ctx) {
    LOGI("Attempting to respawn %s via %s", ctx.appPkg.c_str(), ctx.serviceComponent.c_str());
    runCommand({"/system/bin/cmd", "package", "set-stopped-state", ctx.appPkg, "false"}, 3'000);
    runCommand({"/system/bin/am", "start-foreground-service", "-n", ctx.serviceComponent, "-a", ctx.startAction}, 4'000);
}

void setSuppressionActive(DaemonContext& ctx, bool active) {
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        ctx.suppressionActive = active;
        if (active && ctx.interactive && ctx.controlFd >= 0) {
            ctx.nextStockCheckAtMs = nowMonotonicMs() + kStockMonitorIntervalMs;
        } else {
            ctx.nextStockCheckAtMs = 0;
        }
        if (!active) {
            ctx.broadcastThawed = false;
            ctx.broadcastRefreezeAtMs = 0;
        }
    }
    if (!active) {
        releaseBroadcastWakeLock();
    }
    ctx.wakeLoop();
}

void handleRequest(DaemonContext& ctx, int fd, bool isControlFd, uint32_t op, uint32_t reqId, const std::vector<uint8_t>& payload) {
    PayloadReader r{payload.data(), payload.size(), 0};
    std::vector<uint8_t> reply;

    switch (op) {
        case kOpPing: {
            appendI32(reply, kProtocolVersion);
            appendI32(reply, static_cast<int32_t>(getpid()));
            sendResponse(fd, reqId, kStatusOk, reply);
            return;
        }
        case kOpRegisterClient: {
            std::string appPkg, stockPkg;
            bool replaceStock = true;
            bool osThemeActive = false;
            if (!r.readString(appPkg) || !r.readString(stockPkg) ||
                !r.readBool(replaceStock) || !r.readBool(osThemeActive)) {
                sendResponse(fd, reqId, kStatusBadRequest, reply);
                return;
            }
            if (!isValidPackageName(appPkg) || !isValidPackageName(stockPkg)) {
                sendResponse(fd, reqId, kStatusBadRequest, reply);
                return;
            }
            int oldControlFd = -1;
            {
                std::lock_guard<std::mutex> lock(ctx.mu);
                if (ctx.controlFd >= 0 && ctx.controlFd != fd) {
                    oldControlFd = ctx.controlFd;
                }
                ctx.controlFd = fd;
                ctx.controlGeneration++;
                ctx.everRegistered = true;
                ctx.connectedAtMs = nowMonotonicMs();
                ctx.disconnectedAtMs = 0;
                ctx.appPkg = appPkg;
                ctx.stockPkg = stockPkg;
                ctx.replaceStockPreferred = replaceStock;
                ctx.osThemeActive = osThemeActive;
                ctx.unregisteredRespawnAttempts = 0;
                ctx.nextRespawnAtMs = 0;
                ctx.sleepBackoffIndex = 0;
                ctx.sleepRespawnPaused = false;
                if (ctx.suppressionActive && ctx.interactive) {
                    ctx.nextStockCheckAtMs = nowMonotonicMs() + kStockMonitorIntervalMs;
                }
            }
            if (oldControlFd >= 0) {
                close(oldControlFd);
            }
            ctx.wakeLoop();
            appendI32(reply, kProtocolVersion);
            sendResponse(fd, reqId, kStatusOk, reply);
            return;
        }
        case kOpUpdateWatchdogState: {
            bool replaceStock = true;
            bool osThemeActive = false;
            if (!r.readBool(replaceStock) || !r.readBool(osThemeActive)) {
                sendResponse(fd, reqId, kStatusBadRequest, reply);
                return;
            }
            {
                std::lock_guard<std::mutex> lock(ctx.mu);
                ctx.replaceStockPreferred = replaceStock;
                ctx.osThemeActive = osThemeActive;
            }
            sendResponse(fd, reqId, kStatusOk, reply);
            return;
        }
        case kOpSetDeviceInteractive: {
            bool interactive = true;
            if (!r.readBool(interactive)) {
                sendResponse(fd, reqId, kStatusBadRequest, reply);
                return;
            }
            {
                std::lock_guard<std::mutex> lock(ctx.mu);
                ctx.interactive = interactive;
                if (interactive) {
                    ctx.sleepRespawnPaused = false;
                    ctx.sleepBackoffIndex = 0;
                    if (ctx.suppressionActive && ctx.controlFd >= 0) {
                        ctx.nextStockCheckAtMs = nowMonotonicMs() + kStockMonitorIntervalMs;
                    }
                } else {
                    ctx.nextStockCheckAtMs = 0;
                }
            }
            ctx.wakeLoop();
            sendResponse(fd, reqId, kStatusOk, reply);
            return;
        }
        case kOpReadFile: {
            std::string path;
            if (!r.readString(path) || path.empty() || path.find("..") != std::string::npos) {
                sendResponse(fd, reqId, kStatusForbidden, reply);
                return;
            }
            char resolved[PATH_MAX];
            if (realpath(path.c_str(), resolved) == nullptr) {
                sendResponse(fd, reqId, kStatusIoError, reply);
                return;
            }
            std::string canonical(resolved);
            bool allowed = (canonical.rfind("/sys/", 0) == 0) || (canonical == "/proc/stat");
            if (!allowed) {
                sendResponse(fd, reqId, kStatusForbidden, reply);
                return;
            }
            std::string content;
            if (!readSmallFile(canonical, content, kMaxReadFileBytes)) {
                sendResponse(fd, reqId, kStatusIoError, reply);
                return;
            }
            appendString(reply, trimString(content));
            sendResponse(fd, reqId, kStatusOk, reply);
            return;
        }
        case kOpGetSystemProp: {
            std::string key, defaultValue;
            if (!r.readString(key) || !r.readString(defaultValue) || key.empty()) {
                sendResponse(fd, reqId, kStatusBadRequest, reply);
                return;
            }
            char propVal[PROP_VALUE_MAX] = {};
            int len = __system_property_get(key.c_str(), propVal);
            std::string result = (len > 0) ? std::string(propVal, static_cast<size_t>(len)) : defaultValue;
            appendString(reply, result);
            sendResponse(fd, reqId, kStatusOk, reply);
            return;
        }
        case kOpSetSystemProp: {
            std::string key, value;
            if (!r.readString(key) || !r.readString(value)) {
                sendResponse(fd, reqId, kStatusBadRequest, reply);
                return;
            }
            if (key != kAllowedWritableProp) {
                sendResponse(fd, reqId, kStatusForbidden, reply);
                return;
            }
            auto res = runCommand({"/system/bin/setprop", key, value}, 2'000);
            sendResponse(fd, reqId, (res.completed && res.exitCode == 0) ? kStatusOk : kStatusIoError, reply);
            return;
        }
        case kOpPutSystemSetting: {
            std::string ns, key, value;
            if (!r.readString(ns) || !r.readString(key) || !r.readString(value)) {
                sendResponse(fd, reqId, kStatusBadRequest, reply);
                return;
            }
            if (!isValidSettingNamespace(ns) || !isValidSettingKey(key)) {
                sendResponse(fd, reqId, kStatusForbidden, reply);
                return;
            }
            auto res = runCommand({"/system/bin/settings", "put", ns, key, value}, 3'000);
            sendResponse(fd, reqId, (res.completed && res.exitCode == 0) ? kStatusOk : kStatusIoError, reply);
            return;
        }
        case kOpSetStockSuppressionActive: {
            bool active = false;
            if (!r.readBool(active)) {
                sendResponse(fd, reqId, kStatusBadRequest, reply);
                return;
            }
            setSuppressionActive(ctx, active);
            // Turning suppression off hands stock back at once; the worker runs it after any
            // in-flight suppression has stopped. The reply does not wait (control op).
            if (!active) requestStockResume(ctx);
            sendResponse(fd, reqId, kStatusOk, reply);
            return;
        }
        case kOpResumeStockAssistant: {
            setSuppressionActive(ctx, false);
            bool ok = resumeStockAndWait(ctx);
            appendU8(reply, ok ? 1 : 0);
            sendResponse(fd, reqId, kStatusOk, reply);
            return;
        }
        case kOpIsStockAssistantActive: {
            bool active = isStockAssistantActive(ctx);
            appendU8(reply, active ? 1 : 0);
            sendResponse(fd, reqId, kStatusOk, reply);
            return;
        }
        case kOpSuppressStockAssistant: {
            bool ok = suppressStockAndWait(ctx);
            appendU8(reply, ok ? 1 : 0);
            sendResponse(fd, reqId, kStatusOk, reply);
            return;
        }
        case kOpSetStockFrozenForBroadcast: {
            bool frozen = true;
            if (!r.readBool(frozen)) {
                sendResponse(fd, reqId, kStatusBadRequest, reply);
                return;
            }
            bool ok = setStockFrozenForBroadcast(ctx, frozen);
            appendU8(reply, ok ? 1 : 0);
            sendResponse(fd, reqId, kStatusOk, reply);
            return;
        }
        case kOpForceStopPackage: {
            std::string pkg;
            if (!r.readString(pkg) || !isValidPackageName(pkg)) {
                sendResponse(fd, reqId, kStatusForbidden, reply);
                return;
            }
            auto res = runCommand({"/system/bin/am", "force-stop", pkg}, 3'000);
            sendResponse(fd, reqId, (res.completed && res.exitCode == 0) ? kStatusOk : kStatusIoError, reply);
            return;
        }
        case kOpLockScreen: {
            auto res = runCommand({"/system/bin/input", "keyevent", "223"}, 2'000);
            sendResponse(fd, reqId, (res.completed && res.exitCode == 0) ? kStatusOk : kStatusIoError, reply);
            return;
        }
        case kOpGetSfFlips: {
            auto res = runCommand({"/system/bin/service", "call", "SurfaceFlinger", "1013"}, 2'000);
            int32_t flips = res.completed ? parseSurfaceFlingerFlips(res.output) : -1;
            appendI32(reply, flips);
            sendResponse(fd, reqId, kStatusOk, reply);
            return;
        }
        case kOpGetDiagnostics: {
            int32_t stockPid = -1;
            bool suppression = false;
            bool interactive = true;
            {
                std::lock_guard<std::mutex> lock(ctx.mu);
                stockPid = static_cast<int32_t>(ctx.cachedStockPid);
                suppression = ctx.suppressionActive;
                interactive = ctx.interactive;
            }
            appendI32(reply, static_cast<int32_t>(getpid()));
            appendI32(reply, stockPid);
            appendU8(reply, suppression ? 1 : 0);
            appendU8(reply, interactive ? 1 : 0);
            sendResponse(fd, reqId, kStatusOk, reply);
            return;
        }
        case kOpShutdown: {
            sendResponse(fd, reqId, kStatusOk, reply);
            ctx.shutdownRequested.store(true);
            ctx.wakeLoop();
            return;
        }
        default: {
            (void)isControlFd;
            sendResponse(fd, reqId, kStatusUnknownOp, reply);
            return;
        }
    }
}

bool isSlowOp(uint32_t op) {
    switch (op) {
        case kOpPutSystemSetting:
        case kOpIsStockAssistantActive:
        case kOpSuppressStockAssistant:
        case kOpResumeStockAssistant:
        case kOpForceStopPackage:
        case kOpLockScreen:
        case kOpGetSfFlips:
            return true;
        default:
            return false;
    }
}

bool readFrameFromFd(int fd, uint32_t& op, uint32_t& reqId, std::vector<uint8_t>& payload, int timeoutMs) {
    uint8_t header[kHeaderSize];
    if (!readExact(fd, header, kHeaderSize, timeoutMs)) return false;
    op = readU32(header);
    reqId = readU32(header + 4);
    uint32_t payloadLen = readU32(header + 8);
    if (payloadLen > kMaxPayloadBytes) return false;
    payload.resize(payloadLen);
    if (payloadLen > 0 && !readExact(fd, payload.data(), payloadLen, timeoutMs)) {
        return false;
    }
    return true;
}

bool authenticatePeer(DaemonContext& ctx, int clientFd) {
    struct ucred cred {};
    socklen_t len = sizeof(cred);
    if (getsockopt(clientFd, SOL_SOCKET, SO_PEERCRED, &cred, &len) != 0) {
        return false;
    }
    if (cred.uid == 0) return true;

    std::string appPkg;
    uid_t allowedUid = 0;
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        appPkg = ctx.appPkg;
        allowedUid = ctx.allowedAppUid;
    }
    if (allowedUid > 0 && cred.uid == allowedUid) return true;

    uid_t refreshed = lookupPackageUid(appPkg);
    if (refreshed > 0) {
        std::lock_guard<std::mutex> lock(ctx.mu);
        ctx.allowedAppUid = refreshed;
        if (cred.uid == refreshed) return true;
    }
    LOGW("Rejected unauthorized peer uid=%u (expected 0 or %u)", cred.uid, refreshed);
    return false;
}

int computePollTimeoutMs(DaemonContext& ctx, int64_t now) {
    std::lock_guard<std::mutex> lock(ctx.mu);
    int64_t nextDeadline = -1;
    auto consider = [&](int64_t ts) {
        if (ts <= 0) return;
        if (nextDeadline < 0 || ts < nextDeadline) nextDeadline = ts;
    };

    if (!ctx.everRegistered) {
        consider(ctx.startedAtMs + kOrphanExitMs);
    }
    if (ctx.broadcastThawed && ctx.broadcastRefreezeAtMs > 0) {
        consider(ctx.broadcastRefreezeAtMs);
    }
    if (ctx.controlFd >= 0) {
        if (ctx.interactive && ctx.suppressionActive && ctx.nextStockCheckAtMs > 0) {
            consider(ctx.nextStockCheckAtMs);
        }
    } else if (ctx.everRegistered && ctx.disconnectedAtMs > 0 && !ctx.restoreRequested) {
        int64_t graceEnd = ctx.disconnectedAtMs + kRestartGraceMs;
        if (now < graceEnd) {
            consider(graceEnd);
        } else if (ctx.nextRespawnAtMs > 0) {
            consider(ctx.nextRespawnAtMs);
        } else {
            consider(now + (ctx.interactive ? 250 : (ctx.sleepRespawnPaused ? 30'000 : 2'000)));
        }
    }

    if (nextDeadline < 0) {
        // Zero wakeups in deep sleep while connected and non-interactive.
        return -1;
    }
    int64_t delta = nextDeadline - now;
    if (delta <= 0) return 0;
    return static_cast<int>(std::min<int64_t>(delta, 60'000));
}

// Handles a hangup or read failure on the control socket that was polled as (fd, generation).
// Returns false and changes nothing when that socket has since been replaced by a new registration.
bool onControlDisconnected(DaemonContext& ctx, int64_t now, int fd, uint64_t generation) {
    std::lock_guard<std::mutex> lock(ctx.mu);
    if (ctx.controlFd != fd || ctx.controlGeneration != generation) {
        LOGI("Ignoring stale event for replaced control socket fd=%d", fd);
        return false;
    }
    close(ctx.controlFd);
    ctx.controlFd = -1;
    int64_t uptime = (ctx.connectedAtMs > 0) ? (now - ctx.connectedAtMs) : 0;
    if (uptime < kRapidCrashUptimeMs) {
        ctx.rapidCrashCount++;
    } else {
        ctx.rapidCrashCount = 0;
    }
    ctx.disconnectedAtMs = now;
    ctx.nextRespawnAtMs = now + kRestartGraceMs;
    ctx.nextStockCheckAtMs = 0;
    LOGW("Control client disconnected (uptime=%lldms, rapidCrashCount=%d)",
         static_cast<long long>(uptime), ctx.rapidCrashCount);
    return true;
}

void tickTimers(DaemonContext& ctx, int64_t now) {
    // 1. Orphan daemon timeout (no client ever registered within 15 s).
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        if (!ctx.everRegistered && now >= ctx.startedAtMs + kOrphanExitMs) {
            LOGI("No client registered within 15s; exiting orphan daemon cleanly");
            ctx.shutdownRequested.store(true);
            return;
        }
    }

    // 2. Broadcast 350 ms safety refreeze timer.
    bool needSafetyRefreeze = false;
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        if (ctx.broadcastThawed && ctx.broadcastRefreezeAtMs > 0 && now >= ctx.broadcastRefreezeAtMs) {
            needSafetyRefreeze = true;
        }
    }
    if (needSafetyRefreeze) {
        LOGW("Broadcast safety refreeze timer fired");
        setStockFrozenForBroadcast(ctx, true);
    }

    // 3. Background 5 s stock escape monitor (while connected, interactive, suppression active).
    bool runStockCheck = false;
    std::string stockPkg;
    pid_t cachedPid = -1;
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        if (ctx.controlFd >= 0 && ctx.interactive && ctx.suppressionActive &&
            !ctx.broadcastThawed && ctx.nextStockCheckAtMs > 0 && now >= ctx.nextStockCheckAtMs) {
            runStockCheck = true;
            stockPkg = ctx.stockPkg;
            cachedPid = ctx.cachedStockPid;
            ctx.nextStockCheckAtMs = now + kStockMonitorIntervalMs;
        }
    }
    if (runStockCheck) {
        bool escaped = false;
        if (cachedPid <= 0 || readProcCmdline(cachedPid) != stockPkg || readProcState(cachedPid) != 'T') {
            escaped = true;
        }
        if (escaped) {
            int64_t backoffMs = kEscapeBackoffMs[0];
            {
                std::lock_guard<std::mutex> lock(ctx.mu);
                if (ctx.lastEscapeAtMs > 0 && (now - ctx.lastEscapeAtMs) >= kEscapeResetMs) {
                    ctx.escapeBackoffIndex = 0;
                }
                int idx = std::min(ctx.escapeBackoffIndex, 4);
                backoffMs = kEscapeBackoffMs[idx];
                if (ctx.escapeBackoffIndex < 4) ctx.escapeBackoffIndex++;
                ctx.lastEscapeAtMs = now;
                ctx.nextStockCheckAtMs = now + backoffMs;
            }
            LOGW("Stock assistant escaped freeze; re-suppressing (next backoff=%lldms)",
                 static_cast<long long>(backoffMs));
            requestStockSuppress(ctx);
        }
    }

    // 4. Crash/uninstall watchdog after control disconnect.
    bool checkWatchdog = false;
    bool replaceStock = true;
    bool interactive = true;
    int rapidCrashes = 0;
    int unregRespawns = 0;
    std::string appPkg;
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        if (ctx.controlFd < 0 && ctx.everRegistered && ctx.disconnectedAtMs > 0 && !ctx.restoreRequested &&
            now >= ctx.disconnectedAtMs + kRestartGraceMs && now >= ctx.nextRespawnAtMs) {
            checkWatchdog = true;
            replaceStock = ctx.replaceStockPreferred;
            interactive = ctx.interactive;
            rapidCrashes = ctx.rapidCrashCount;
            unregRespawns = ctx.unregisteredRespawnAttempts;
            appPkg = ctx.appPkg;
        }
    }
    if (!checkWatchdog) return;

    if (!replaceStock) {
        requestStockRestore(ctx, "user_opted_out");
        return;
    }

    if (!isPackageInstalledAndEnabled(appPkg)) {
        requestStockRestore(ctx, "uninstalled_or_disabled");
        return;
    }

    if (rapidCrashes >= kRapidCrashLimit) {
        requestStockRestore(ctx, "rapid_crash_circuit_breaker");
        return;
    }

    if (unregRespawns >= kUnregisteredRespawnLimit) {
        requestStockRestore(ctx, "unregistered_respawn_circuit_breaker");
        return;
    }

    if (!interactive) {
        bool paused = false;
        {
            std::lock_guard<std::mutex> lock(ctx.mu);
            while (!ctx.sleepRespawnTimestamps.empty() &&
                   (now - ctx.sleepRespawnTimestamps.front()) > kSleepWindowMs) {
                ctx.sleepRespawnTimestamps.pop_front();
            }
            if (static_cast<int>(ctx.sleepRespawnTimestamps.size()) >= kSleepMaxRespawnsPerWindow) {
                ctx.sleepRespawnPaused = true;
                ctx.nextRespawnAtMs = now + 30'000;
                paused = true;
            }
        }
        if (paused) return;
    }

    attemptRespawn(ctx);

    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        ctx.unregisteredRespawnAttempts++;
        if (ctx.interactive) {
            ctx.nextRespawnAtMs = now + kInteractiveRespawnIntervalMs;
        } else {
            ctx.sleepRespawnTimestamps.push_back(now);
            int idx = std::min(ctx.sleepBackoffIndex, 3);
            ctx.nextRespawnAtMs = now + kSleepBackoffMs[idx];
            if (ctx.sleepBackoffIndex < 3) ctx.sleepBackoffIndex++;
        }
    }
}

void parseArgs(int argc, char** argv, DaemonContext& ctx) {
    for (int i = 1; i < argc; ++i) {
        std::string arg(argv[i]);
        if (arg.rfind("--app-pkg=", 0) == 0) {
            std::string v = arg.substr(10);
            if (isValidPackageName(v)) ctx.appPkg = v;
        } else if (arg.rfind("--app-uid=", 0) == 0) {
            unsigned long u = strtoul(arg.c_str() + 10, nullptr, 10);
            if (u > 0 && u <= UINT_MAX) ctx.allowedAppUid = static_cast<uid_t>(u);
        } else if (arg.rfind("--stock-pkg=", 0) == 0) {
            std::string v = arg.substr(12);
            if (isValidPackageName(v)) ctx.stockPkg = v;
        } else if (arg.rfind("--service-component=", 0) == 0) {
            ctx.serviceComponent = arg.substr(20);
        } else if (arg.rfind("--start-action=", 0) == 0) {
            ctx.startAction = arg.substr(15);
        }
    }
    if (ctx.allowedAppUid == 0) {
        ctx.allowedAppUid = lookupPackageUid(ctx.appPkg);
    }
}

int bindAbstractSocket() {
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC | SOCK_NONBLOCK, 0);
    if (fd < 0) return -1;

    struct sockaddr_un addr {};
    addr.sun_family = AF_UNIX;
    addr.sun_path[0] = '\0';
    size_t nameLen = strlen(kSocketName);
    memcpy(addr.sun_path + 1, kSocketName, nameLen);
    socklen_t addrLen = static_cast<socklen_t>(offsetof(struct sockaddr_un, sun_path) + 1 + nameLen);

    if (bind(fd, reinterpret_cast<struct sockaddr*>(&addr), addrLen) != 0) {
        int saved = errno;
        close(fd);
        errno = saved;
        return -1;
    }
    if (listen(fd, 16) != 0) {
        int saved = errno;
        close(fd);
        errno = saved;
        return -1;
    }
    return fd;
}

}  // namespace

int main(int argc, char** argv) {
    signal(SIGPIPE, SIG_IGN);

    DaemonContext ctx;
    ctx.startedAtMs = nowMonotonicMs();
    parseArgs(argc, argv, ctx);

    int listenFd = bindAbstractSocket();
    if (listenFd < 0) {
        if (errno == EADDRINUSE) {
            LOGI("Daemon already listening on @%s; exiting 0", kSocketName);
            return 0;
        }
        LOGE("Failed to bind abstract socket @%s: %s", kSocketName, strerror(errno));
        return 1;
    }

    ctx.wakeFd = eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
    if (ctx.wakeFd < 0) {
        close(listenFd);
        return 1;
    }

    LOGI("VoimaPanelDaemon started (pid=%d, appPkg=%s, appUid=%u)",
         getpid(), ctx.appPkg.c_str(), ctx.allowedAppUid);

    std::thread stockWorker(runStockWorker, std::ref(ctx));

    while (!ctx.shutdownRequested.load()) {
        int ctrlFd = -1;
        uint64_t ctrlGen = 0;
        {
            std::lock_guard<std::mutex> lock(ctx.mu);
            ctrlFd = ctx.controlFd;
            ctrlGen = ctx.controlGeneration;
        }

        std::vector<struct pollfd> pfds;
        pfds.push_back({listenFd, POLLIN, 0});
        pfds.push_back({ctx.wakeFd, POLLIN, 0});
        if (ctrlFd >= 0) {
            pfds.push_back({ctrlFd, POLLIN | POLLHUP | POLLERR, 0});
        }

        int timeoutMs = computePollTimeoutMs(ctx, nowMonotonicMs());
        int pr = poll(pfds.data(), static_cast<nfds_t>(pfds.size()), timeoutMs);
        if (pr < 0) {
            if (errno == EINTR) continue;
            LOGE("poll() error: %s", strerror(errno));
            break;
        }

        // Drain wake eventfd.
        if (pfds[1].revents & POLLIN) {
            uint64_t val = 0;
            while (read(ctx.wakeFd, &val, sizeof(val)) > 0) {}
        }

        // Handle the persistent control socket before accepting new connections, so a stale hangup
        // is processed while its socket is still the registered one. The generation guard covers the
        // remaining case of the socket being replaced before this event is dispatched.
        if (ctrlFd >= 0 && pfds.size() > 2) {
            short rev = pfds[2].revents;
            if (rev & (POLLHUP | POLLERR | POLLNVAL)) {
                onControlDisconnected(ctx, nowMonotonicMs(), ctrlFd, ctrlGen);
            } else if (rev & POLLIN) {
                uint32_t op = 0, reqId = 0;
                std::vector<uint8_t> payload;
                if (!readFrameFromFd(ctrlFd, op, reqId, payload, 3'000)) {
                    onControlDisconnected(ctx, nowMonotonicMs(), ctrlFd, ctrlGen);
                } else {
                    handleRequest(ctx, ctrlFd, true, op, reqId, payload);
                }
            }
        }

        // Accept new connections.
        if (pfds[0].revents & POLLIN) {
            while (true) {
                int cfd = accept4(listenFd, nullptr, nullptr, SOCK_CLOEXEC | SOCK_NONBLOCK);
                if (cfd < 0) {
                    if (errno == EAGAIN || errno == EWOULDBLOCK) break;
                    if (errno == EINTR) continue;
                    break;
                }
                if (!authenticatePeer(ctx, cfd)) {
                    close(cfd);
                    continue;
                }
                // Peek first frame on newly accepted socket to distinguish control registration vs transient op.
                uint32_t op = 0, reqId = 0;
                std::vector<uint8_t> payload;
                if (!readFrameFromFd(cfd, op, reqId, payload, 3'000)) {
                    close(cfd);
                    continue;
                }
                if (op == kOpRegisterClient) {
                    handleRequest(ctx, cfd, true, op, reqId, payload);
                } else if (isSlowOp(op)) {
                    {
                        std::lock_guard<std::mutex> lock(ctx.mu);
                        ctx.activeRequestThreads++;
                    }
                    std::thread([&ctx, cfd, op, reqId, payload = std::move(payload)]() {
                        handleRequest(ctx, cfd, false, op, reqId, payload);
                        close(cfd);
                        std::lock_guard<std::mutex> lock(ctx.mu);
                        ctx.activeRequestThreads--;
                        ctx.cv.notify_all();
                    }).detach();
                } else {
                    handleRequest(ctx, cfd, false, op, reqId, payload);
                    close(cfd);
                }
            }
        }

        tickTimers(ctx, nowMonotonicMs());
    }

    // Let the stock worker finish its current step (a pending restore still runs first), then wait for
    // request threads, which all hold a reference to ctx.
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        ctx.stockWorkerStop = true;
        ctx.stockEpoch.fetch_add(1);  // Cancel an in-flight suppression at its next step.
        ctx.cv.notify_all();
    }
    stockWorker.join();
    {
        std::unique_lock<std::mutex> lock(ctx.mu);
        ctx.cv.wait(lock, [&ctx]() { return ctx.activeRequestThreads == 0; });
    }

    releaseBroadcastWakeLock();
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        if (ctx.controlFd >= 0) {
            close(ctx.controlFd);
            ctx.controlFd = -1;
        }
    }
    close(ctx.wakeFd);
    close(listenFd);
    LOGI("VoimaPanelDaemon exiting cleanly");
    return 0;
}
