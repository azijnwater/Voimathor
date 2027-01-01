// Clean-room native root helper daemon for Voimathor (AYN Thor, Android 13 / API 33).
// Compiled as a C++17 PIE executable packaged as libvoima_panel_daemon.so.

#include <android/log.h>
#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <linux/uinput.h>
#include <poll.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/eventfd.h>
#include <sys/ioctl.h>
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
#include <list>
#include <mutex>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>

namespace {

constexpr const char* kLogTag = "VoimaPanelDaemon";
const char* kSocketName = "voima_panel_helper_v1";
constexpr int32_t kProtocolVersion = 1;
constexpr size_t kHeaderSize = 12;
constexpr uint32_t kMaxPayloadBytes = 256 * 1024;
constexpr size_t kMaxReadFileBytes = 64 * 1024;
constexpr int32_t kMaxBatchReadCount = 128;
constexpr int32_t kMaxSampleZonesPerGroup = 64;
constexpr size_t kMaxCachedFds = 64;
constexpr const char* kWakeLockTag = "voima_stock_bcast";
constexpr const char* kAllowedWritableProp = "sys.temp.disabled.touch";
// "1" while AYN's equalizer has Voimathor's levels. The app that made it, and always runs, puts its own back when it starts.
constexpr const char* kEqualizerProp = "sys.voima.equalizer";
constexpr const char* kRecentsFocusLockProp = "sys.voima.recents_focus_lock";
constexpr const char* kWallpaperDimProp = "sys.voima.wallpaper_dim";
// The charging power level to put back while the charge limit holds Direct Power Supply on, "0" for none. Else empty.
constexpr const char* kChargeLimitProp = "sys.voima.charge_limit";
// "1" while AYN's 80 % box is ticked because of Voimathor's limit. Else empty.
constexpr const char* kChargeBoxProp = "sys.voima.charge_box";
constexpr const char* kEqualizerApp = "com.odin.settings";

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
constexpr uint32_t kOpReadFilesBatch = 19;
constexpr uint32_t kOpSamplePower = 20;
constexpr uint32_t kOpOpenKeyboard = 21;
constexpr uint32_t kOpIsAynButtonDown = 22;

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
// Stock is one of the last to get a screen broadcast, and Android waits up to 10 s for each receiver before it. Stopped
// before its turn, it holds up the broadcast for those 10 s itself. The app says when the broadcast is through, so this
// is only for when it can't.
constexpr int64_t kOrderedBroadcastMs = 15'000;
// For a broadcast that goes to everyone at once. Nobody says when stock has had it.
constexpr int64_t kPlainBroadcastMs = 350;
// Android tells the apps one by one that it has started, and gives each of them a minute. Nobody says when it is stock's
// turn, so for this long after a start the daemon looks whether Android waits for it.
constexpr int64_t kBootBroadcastMs = 180'000;
constexpr int64_t kBootCheckIntervalMs = 2'000;
constexpr int64_t kStockMonitorIntervalMs = 5'000;
constexpr long kPidfdOpen = 434;  // The same number everywhere, and not in every NDK header.
constexpr int64_t kVerifiedCleanTtlMs = 2'000;
// Something that keeps starting the stock panel must not wear this out: until the next look both panels answer the button.
constexpr int64_t kEscapeBackoffMs[] = {3'000, 3'000, 15'000, 30'000};
constexpr int kEscapeBackoffLast = 3;
// A new process that waits for its takeover is stopped meanwhile, but not before Android has finished starting it.
constexpr int64_t kLooseProcessMs = 2'000;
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

bool isKeyBitSet(const uint8_t* bits, int code) {
    return (bits[code / 8] >> (code % 8)) & 1;
}

// Any device will do: the firmware goes by the same key code and doesn't look at the device either.
bool isAynButtonDown() {
    DIR* dir = opendir("/dev/input");
    if (!dir) return false;
    bool down = false;
    while (!down) {
        const dirent* entry = readdir(dir);
        if (!entry) break;
        if (strncmp(entry->d_name, "event", 5) != 0) continue;
        int fd = openat(dirfd(dir), entry->d_name, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
        if (fd < 0) continue;
        uint8_t bits[KEY_MAX / 8 + 1] = {};
        down = ioctl(fd, EVIOCGKEY(sizeof(bits)), bits) >= 0 && isKeyBitSet(bits, KEY_F24);
        close(fd);
    }
    closedir(dir);
    return down;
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

void appendU64(std::vector<uint8_t>& out, uint64_t v) {
    for (int i = 0; i < 8; ++i) {
        out.push_back(static_cast<uint8_t>((v >> (i * 8)) & 0xFF));
    }
}

void appendI64(std::vector<uint8_t>& out, int64_t v) {
    appendU64(out, static_cast<uint64_t>(v));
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

uint64_t readU64(const uint8_t* p) {
    uint64_t v = 0;
    for (int i = 0; i < 8; ++i) {
        v |= static_cast<uint64_t>(p[i]) << (i * 8);
    }
    return v;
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

    bool readI64(int64_t& out) {
        if (pos + 8 > size) return false;
        out = static_cast<int64_t>(readU64(data + pos));
        pos += 8;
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

enum class ReadFileResult {
    Ok,
    Forbidden,
    IoError,
};

bool isAllowedCanonicalReadPath(const std::string& canonical) {
    return canonical.rfind("/sys/", 0) == 0 ||
           canonical == "/proc/stat" ||
           canonical == "/proc/meminfo";
}

// Scans `out` from `scanPos` for `/proc/stat`'s leading `cpu*` lines. Once a non-`cpu` line
// follows at least one `cpu` line, truncates `out` right before that line and returns true.
bool truncateAfterProcStatCpuLines(std::string& out, size_t& scanPos, bool& sawCpuLine) {
    while (scanPos < out.size()) {
        size_t nl = out.find('\n', scanPos);
        size_t lineEnd = (nl == std::string::npos) ? out.size() : nl;
        size_t i = scanPos;
        while (i < lineEnd && (out[i] == ' ' || out[i] == '\t')) ++i;
        size_t rem = lineEnd - i;
        if (nl == std::string::npos && rem < 3) {
            return false;
        }
        bool isCpu = (rem >= 3 && out[i] == 'c' && out[i + 1] == 'p' && out[i + 2] == 'u');
        if (isCpu) {
            sawCpuLine = true;
        } else if (sawCpuLine) {
            out.resize(scanPos);
            return true;
        }
        if (nl == std::string::npos) {
            return false;
        }
        scanPos = nl + 1;
    }
    return false;
}

bool preadFileFromStart(int fd, std::string& out, size_t maxBytes, bool truncateProcStat, bool singleReadHint) {
    out.clear();
    char buf[4096];
    off_t offset = 0;
    size_t scanPos = 0;
    bool sawCpuLine = false;
    while (out.size() < maxBytes) {
        size_t toRead = std::min(sizeof(buf), maxBytes - out.size());
        ssize_t n = pread(fd, buf, toRead, offset);
        if (n > 0) {
            out.append(buf, static_cast<size_t>(n));
            offset += n;
            if (truncateProcStat && truncateAfterProcStatCpuLines(out, scanPos, sawCpuLine)) {
                return true;
            }
            if (singleReadHint && static_cast<size_t>(n) < toRead) {
                return true;
            }
        } else if (n == 0) {
            return true;
        } else if (errno == EINTR) {
            continue;
        } else {
            return false;
        }
    }
    return true;
}

// Thread-safe LRU cache of up to kMaxCachedFds read-only FDs for validated /sys/, /proc/stat, and
// /proc/meminfo paths. Uses realpath() once on cache miss and pread(..., 0) on cache hit.
class CachedFdReader {
public:
    ~CachedFdReader() { clear(); }

    void clear() {
        std::lock_guard<std::mutex> lock(mu_);
        for (auto& e : lru_) {
            if (e.fd >= 0) close(e.fd);
        }
        lru_.clear();
        index_.clear();
    }

    size_t size() const {
        std::lock_guard<std::mutex> lock(mu_);
        return lru_.size();
    }

    ReadFileResult readAllowed(const std::string& path, std::string& out, size_t maxBytes) {
        return readWithValidator(path, out, maxBytes, isAllowedCanonicalReadPath, true);
    }

    ReadFileResult readWithValidator(
        const std::string& path,
        std::string& out,
        size_t maxBytes,
        bool (*validator)(const std::string&),
        bool rejectDotDot) {
        if (path.empty() || (rejectDotDot && path.find("..") != std::string::npos)) {
            return ReadFileResult::Forbidden;
        }

        std::lock_guard<std::mutex> lock(mu_);
        auto it = index_.find(path);
        if (it != index_.end()) {
            lru_.splice(lru_.begin(), lru_, it->second);
            Entry& entry = *it->second;
            if (preadFileFromStart(entry.fd, out, maxBytes, entry.isProcStat, entry.isSysfs)) {
                return ReadFileResult::Ok;
            }
            // Evict and reopen once on read error.
            std::string canonical = entry.canonical;
            bool isProcStat = entry.isProcStat;
            bool isSysfs = entry.isSysfs;
            close(entry.fd);
            lru_.erase(it->second);
            index_.erase(it);

            int fd = open(canonical.c_str(), O_RDONLY | O_CLOEXEC);
            if (fd < 0) return ReadFileResult::IoError;
            if (!preadFileFromStart(fd, out, maxBytes, isProcStat, isSysfs)) {
                close(fd);
                return ReadFileResult::IoError;
            }
            insertLocked(path, canonical, fd, isProcStat, isSysfs);
            return ReadFileResult::Ok;
        }

        char resolved[PATH_MAX];
        if (realpath(path.c_str(), resolved) == nullptr) {
            return ReadFileResult::IoError;
        }
        std::string canonical(resolved);
        if (!validator(canonical)) {
            return ReadFileResult::Forbidden;
        }

        int fd = open(canonical.c_str(), O_RDONLY | O_CLOEXEC);
        if (fd < 0) {
            return ReadFileResult::IoError;
        }
        bool isProcStat = (canonical == "/proc/stat");
        bool isSysfs = (canonical.rfind("/sys/", 0) == 0);
        if (!preadFileFromStart(fd, out, maxBytes, isProcStat, isSysfs)) {
            close(fd);
            return ReadFileResult::IoError;
        }
        insertLocked(path, canonical, fd, isProcStat, isSysfs);
        return ReadFileResult::Ok;
    }

private:
    struct Entry {
        std::string key;
        std::string canonical;
        int fd;
        bool isProcStat;
        bool isSysfs;
    };

    void insertLocked(const std::string& key, const std::string& canonical, int fd, bool isProcStat, bool isSysfs) {
        if (lru_.size() >= kMaxCachedFds) {
            Entry& oldest = lru_.back();
            if (oldest.fd >= 0) close(oldest.fd);
            index_.erase(oldest.key);
            lru_.pop_back();
        }
        lru_.push_front({key, canonical, fd, isProcStat, isSysfs});
        index_[key] = lru_.begin();
    }

    mutable std::mutex mu_;
    std::list<Entry> lru_;
    std::unordered_map<std::string, std::list<Entry>::iterator> index_;
};

// Matches SamplePaths.parseLeadingInt (first contiguous ASCII digit run, not a negative number).
bool parseLeadingInt(const std::string& s, int32_t& out) {
    size_t i = 0;
    while (i < s.size() && !isdigit(static_cast<unsigned char>(s[i]))) ++i;
    if (i == s.size()) return false;
    if (i > 0 && s[i - 1] == '-') return false;
    int64_t v = 0;
    while (i < s.size() && isdigit(static_cast<unsigned char>(s[i]))) {
        if (v < 1'000'000) v = v * 10 + (s[i] - '0');
        ++i;
    }
    out = static_cast<int32_t>(v);
    return true;
}

// Matches Kotlin trim().toIntOrNull().
bool parseExactInt32(const std::string& raw, int32_t& out) {
    std::string s = trimString(raw);
    if (s.empty()) return false;
    char* end = nullptr;
    errno = 0;
    long long v = strtoll(s.c_str(), &end, 10);
    if (errno != 0 || end == s.c_str() || *end != '\0') return false;
    if (v < INT32_MIN || v > INT32_MAX) return false;
    out = static_cast<int32_t>(v);
    return true;
}

// Matches ThermalZones.parseTempC scaled to millidegrees Celsius (valid in -20.0..150.0 C).
bool parseThermalMilliC(int32_t raw, int32_t& outMilliC) {
    int64_t a = raw < 0 ? -static_cast<int64_t>(raw) : static_cast<int64_t>(raw);
    int64_t milliC = 0;
    if (a >= 1000) {
        milliC = static_cast<int64_t>(raw);
    } else if (a >= 150) {
        milliC = static_cast<int64_t>(raw) * 100LL;
    } else {
        milliC = static_cast<int64_t>(raw) * 1000LL;
    }
    if (milliC < -20'000 || milliC > 150'000) return false;
    outMilliC = static_cast<int32_t>(milliC);
    return true;
}

struct CpuCoreStat {
    int32_t cpuId;
    int64_t busy;
    int64_t total;
};

// Matches ProcStat.parse: idle = f3 + f4, busy = f0 + f1 + f2 + f5 + f6 + f7, total = busy + idle.
std::vector<CpuCoreStat> parseProcStatCores(const std::string& text) {
    std::vector<CpuCoreStat> out;
    out.reserve(8);
    size_t pos = 0;
    const size_t len = text.size();
    while (pos < len) {
        size_t nl = text.find('\n', pos);
        size_t end = (nl == std::string::npos) ? len : nl;
        size_t i = pos;
        while (i < end && static_cast<unsigned char>(text[i]) <= ' ') ++i;
        if (i + 3 < end && text[i] == 'c' && text[i + 1] == 'p' && text[i + 2] == 'u' &&
            text[i + 3] >= '0' && text[i + 3] <= '9') {
            i += 3;
            int32_t cpu = 0;
            while (i < end && text[i] >= '0' && text[i] <= '9') {
                cpu = cpu * 10 + (text[i++] - '0');
            }
            if (i < end && static_cast<unsigned char>(text[i]) <= ' ') {
                int64_t f[8] = {0, 0, 0, 0, 0, 0, 0, 0};
                int count = 0;
                while (i < end && count < 8) {
                    while (i < end && static_cast<unsigned char>(text[i]) <= ' ') ++i;
                    if (i >= end || text[i] < '0' || text[i] > '9') break;
                    int64_t v = 0;
                    while (i < end && text[i] >= '0' && text[i] <= '9') {
                        v = v * 10 + (text[i++] - '0');
                    }
                    f[count++] = v;
                }
                if (count >= 4) {
                    int64_t idle = f[3] + f[4];
                    int64_t busy = f[0] + f[1] + f[2] + f[5] + f[6] + f[7];
                    out.push_back({cpu, busy, busy + idle});
                }
            }
        } else if (!out.empty() &&
                   (i + 2 >= end || text[i] != 'c' || text[i + 1] != 'p' || text[i + 2] != 'u')) {
            break;
        }
        if (nl == std::string::npos) break;
        pos = nl + 1;
    }
    return out;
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

/** How the stock panel came back. The app names these numbers (StockReturn in DaemonProtocol.kt). */
enum class StockReturn : uint8_t { None = 0, NewProcess = 1, RunsAgain = 2, NoProcess = 3, ServiceStarted = 4 };

struct DaemonContext;
bool suppressStockAssistant(DaemonContext& ctx, uint64_t epoch);
bool resumeStockAssistant(DaemonContext& ctx);
void performStockRestore(DaemonContext& ctx, const char* reason);
bool isStockTccServicesRunning(DaemonContext& ctx);
bool doesBroadcastWaitForStock(DaemonContext& ctx);
ReadFileResult readAllowedCachedFile(DaemonContext& ctx, const std::string& path, std::string& out, size_t maxBytes);

int defaultKillPid(pid_t pid, int sig) {
    return kill(pid, sig);
}

struct DaemonContext {
    // Stock operations run by the stock worker; a host test swaps them for fakes.
    bool (*suppressOp)(DaemonContext&, uint64_t) = suppressStockAssistant;
    bool (*resumeOp)(DaemonContext&) = resumeStockAssistant;
    void (*restoreOp)(DaemonContext&, const char*) = performStockRestore;
    bool (*tccRunningOp)(DaemonContext&) = isStockTccServicesRunning;
    bool (*broadcastWaitsOp)(DaemonContext&) = doesBroadcastWaitForStock;
    ReadFileResult (*readFileOp)(DaemonContext&, const std::string&, std::string&, size_t) = readAllowedCachedFile;
    int64_t (*clockOp)() = nowMonotonicMs;
    std::string (*readProcCmdlineOp)(pid_t) = readProcCmdline;
    char (*readProcStateOp)(pid_t) = readProcState;
    std::vector<pid_t> (*findPidsOp)(const std::string&) = findPidsByCmdline;
    int (*killOp)(pid_t, int) = defaultKillPid;

    CachedFdReader fileCache;

    std::string appPkg = "fi.voima.thor";
    std::string stockPkg = "com.odin.dualscreen.assistant";
    bool leaveStockAlone = false;
    std::string serviceComponent = "fi.voima.thor/fi.voima.thor.panel.service.ThorPanelService";
    std::string startAction = "fi.voima.thor.panel.action.START";
    // Which installed version of the app started this daemon; it outlives an app update.
    std::string installId;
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
    bool interactive = true;
    bool suppressionActive = false;

    pid_t cachedStockPid = -1;
    pid_t verifiedCleanPid = -1;
    int64_t verifiedCleanAtMs = 0;
    uint64_t stockVerifyGeneration = 0;
    bool broadcastThawed = false;
    int64_t broadcastThawedAtMs = 0;
    int64_t broadcastRefreezeAtMs = 0;
    int64_t bootCheckAtMs = 0;  // 0: Android's start is long enough ago.

    int rapidCrashCount = 0;
    int unregisteredRespawnAttempts = 0;
    int64_t nextRespawnAtMs = 0;
    int sleepBackoffIndex = 0;
    bool sleepRespawnPaused = false;
    std::deque<int64_t> sleepRespawnTimestamps;

    int64_t nextStockCheckAtMs = 0;
    int64_t takeoverPauseUntilMs = 0;  // No new takeover before this, however often the stock panel comes back.
    bool takeoverRunning = false;
    // A new process seen during such a pause, and since when. Once stopped it may still have a panel to open.
    pid_t loosePid = -1;
    int64_t looseSinceMs = 0;
    pid_t heldPid = -1;
    // Says at once when the process that was taken over ends. The main loop's own.
    int stockWatchFd = -1;
    pid_t watchedPid = -1;
    int escapeBackoffIndex = 0;
    int64_t lastEscapeAtMs = 0;

    // For the bug report: how often the stock panel came back since the daemon started, and how the last time.
    int stockReturns = 0;
    int64_t lastStockReturnAtMs = 0;
    StockReturn lastStockReturn = StockReturn::None;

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
    uint64_t verifyDone = 0;
    bool bootCheckRequested = false;
    bool restoreRequested = false;
    bool restoreDone = false;
    std::string restoreReason;
    bool stockWorkerStop = false;
    // Bumped when a resume or restore is requested; an in-flight suppress attempt compares it before
    // every kill / SIGSTOP and stops early, so it can never undo the newer request.
    std::atomic<uint64_t> stockEpoch{0};
    // Detached request threads still holding a reference to this context.
    int activeRequestThreads = 0;
    int keyboardFd = -1;  // The connection of the open keyboard; it counts as a request thread too.

    void wakeLoop() const {
        if (wakeFd >= 0) {
            uint64_t one = 1;
            ssize_t ignored = write(wakeFd, &one, sizeof(one));
            (void)ignored;
        }
    }
};

ReadFileResult readAllowedCachedFile(DaemonContext& ctx, const std::string& path, std::string& out, size_t maxBytes) {
    return ctx.fileCache.readAllowed(path, out, maxBytes);
}

void noteStockReturnLocked(DaemonContext& ctx, StockReturn how) {
    ctx.stockReturns++;
    ctx.lastStockReturn = how;
    ctx.lastStockReturnAtMs = nowMonotonicMs();
}

void clearVerifiedCleanLocked(DaemonContext& ctx) {
    ctx.verifiedCleanPid = -1;
    ctx.verifiedCleanAtMs = 0;
    ctx.stockVerifyGeneration++;
}

void releaseBroadcastWakeLock() {
    writeTextFile("/sys/power/wake_unlock", kWakeLockTag);
}

void acquireBroadcastWakeLock() {
    writeTextFile("/sys/power/wake_lock", std::string(kWakeLockTag) + " 1500000000");
}

bool hasChip(const char* wanted) {
    char soc[PROP_VALUE_MAX] = {};
    __system_property_get("ro.soc.model", soc);
    return strcmp(soc, wanted) == 0;
}

/** The chip that tells a Thor Lite from the others (Thor.kt). */
bool isThorLite() { return hasChip("SM8250"); }

/** On a Retroid Pocket Duo the maker's panel is left alone (DeviceProfile.kt): never stopped, killed or started. */
bool isRetroidDuo() { return hasChip("CQ7790S"); }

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
        clearVerifiedCleanLocked(ctx);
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

    bool ready = false;
    uint64_t stopGen = 0;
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
        // Android waits up to 10 s for a stopped receiver: during a screen broadcast it runs on until the refreeze.
        std::lock_guard<std::mutex> lock(ctx.mu);
        if (!cancelled()) {
            if (!ctx.broadcastThawed) ctx.killOp(newPid, SIGSTOP);
            ready = true;
            stopGen = ctx.stockVerifyGeneration;
        }
    }

    // Always re-enable package & components on disk.
    reenableStockOnDisk(stockPkg);

    if (!ready) return false;
    if (cancelled()) {
        // A resume or restore arrived after the stop; it runs next on this worker and continues or
        // kills the stopped process. Never report this attempt as a success.
        return false;
    }
    sleepMs(50);
    auto currentPids = ctx.findPidsOp(stockPkg);
    if (currentPids.size() != 1 || currentPids[0] != newPid) return false;
    bool frozen = ctx.readProcStateOp(newPid) == 'T' && !ctx.tccRunningOp(ctx);
    int64_t verifiedAt = ctx.clockOp();
    std::lock_guard<std::mutex> lock(ctx.mu);
    // The refreeze at the end of a broadcast stops it and has TccServices checked.
    if (!frozen && !ctx.broadcastThawed) return false;
    ctx.cachedStockPid = newPid;
    if (frozen && !ctx.broadcastThawed && !cancelled() && ctx.suppressionActive && ctx.stockVerifyGeneration == stopGen) {
        ctx.verifiedCleanPid = newPid;
        ctx.verifiedCleanAtMs = verifiedAt;
    }
    return true;
}

bool suppressStockAssistant(DaemonContext& ctx, uint64_t epoch) {
    if (ctx.leaveStockAlone) return false;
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
    if (ctx.leaveStockAlone) return true;
    std::string stockPkg;
    pid_t heldPid = -1;
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        stockPkg = ctx.stockPkg;
        ctx.broadcastThawed = false;
        ctx.broadcastRefreezeAtMs = 0;
        heldPid = ctx.heldPid;
        ctx.heldPid = -1;
        clearVerifiedCleanLocked(ctx);
    }
    releaseBroadcastWakeLock();
    reenableStockOnDisk(stockPkg);
    for (pid_t p : findPidsByCmdline(stockPkg)) {
        // A held one slept through presses of the AYN button, and Android starts another.
        kill(p, p == heldPid ? SIGKILL : SIGCONT);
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
    clearVerifiedCleanLocked(ctx);
    ctx.stockEpoch.fetch_add(1);
    ctx.cv.notify_all();
    return ++ctx.resumeRequested;
}

void requestStockRestore(DaemonContext& ctx, const char* reason) {
    std::lock_guard<std::mutex> lock(ctx.mu);
    if (ctx.restoreRequested) return;
    ctx.restoreRequested = true;
    ctx.restoreReason = reason;
    clearVerifiedCleanLocked(ctx);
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
    if (ctx.leaveStockAlone) return false;
    std::string stockPkg;
    pid_t cachedPid = -1;
    bool thawed = false;
    pid_t cleanPid = -1;
    int64_t cleanAtMs = 0;
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        stockPkg = ctx.stockPkg;
        cachedPid = ctx.cachedStockPid;
        thawed = ctx.broadcastThawed;
        cleanPid = ctx.verifiedCleanPid;
        cleanAtMs = ctx.verifiedCleanAtMs;
    }
    if (thawed) return false;

    // Inspect the cached PID directly before scanning /proc or forking dumpsys.
    if (cachedPid > 0 && ctx.readProcCmdlineOp(cachedPid) == stockPkg) {
        char state = ctx.readProcStateOp(cachedPid);
        if (state != '\0' && state != 'T') {
            return true;
        }
        // TccServices can stay registered across SIGSTOP, so only skip dumpsys when this exact
        // stopped PID was recently confirmed free of it.
        if (state == 'T' && cleanPid > 0 && cleanPid == cachedPid) {
            int64_t now = ctx.clockOp();
            if (now >= cleanAtMs && (now - cleanAtMs) < kVerifiedCleanTtlMs) {
                return false;
            }
        }
    }

    // Check /proc before forking dumpsys: any running process proves stock is active.
    auto pids = ctx.findPidsOp(stockPkg);
    if (!pids.empty()) {
        pid_t runningPid = -1;
        for (pid_t p : pids) {
            char state = ctx.readProcStateOp(p);
            if (state != '\0' && state != 'T') {
                runningPid = p;
                break;
            }
        }
        pid_t toCache = (runningPid > 0) ? runningPid : pids[0];
        {
            std::lock_guard<std::mutex> lock(ctx.mu);
            if (ctx.stockPkg == stockPkg && ctx.cachedStockPid != toCache) {
                ctx.cachedStockPid = toCache;
                if (ctx.verifiedCleanPid != toCache) {
                    ctx.verifiedCleanPid = -1;
                    ctx.verifiedCleanAtMs = 0;
                }
            }
        }
        if (runningPid > 0) {
            return true;
        }
    }

    if (ctx.tccRunningOp(ctx)) {
        std::lock_guard<std::mutex> lock(ctx.mu);
        ctx.verifiedCleanPid = -1;
        ctx.verifiedCleanAtMs = 0;
        return true;
    }
    return false;
}

// Fast path for the Android 13 ordered-broadcast dance: only a signal and the wake lock change here.
// Any slower verification is handed to the stock worker so the reply stays well inside the 3 s
// control timeout.
bool setStockFrozenForBroadcast(DaemonContext& ctx, bool frozen, bool ordered = true) {
    if (ctx.leaveStockAlone) return false;
    std::string stockPkg;
    pid_t targetPid = -1;
    bool suppressionOn = false;
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        stockPkg = ctx.stockPkg;
        targetPid = ctx.cachedStockPid;
        suppressionOn = ctx.suppressionActive;
    }
    if (targetPid <= 0 || ctx.readProcCmdlineOp(targetPid) != stockPkg) {
        auto pids = ctx.findPidsOp(stockPkg);
        if (!pids.empty()) {
            targetPid = pids[0];
            std::lock_guard<std::mutex> lock(ctx.mu);
            if (suppressionOn && ctx.controlFd >= 0) {
                // Not the one that was taken over, so it is up for a takeover, also while it runs for this broadcast.
                ctx.nextStockCheckAtMs = nowMonotonicMs();
            } else if (ctx.cachedStockPid != targetPid) {
                ctx.cachedStockPid = targetPid;
                clearVerifiedCleanLocked(ctx);
            }
        } else {
            targetPid = -1;
        }
    }

    if (!frozen) {
        // Thaw for Android 13 ordered broadcast delivery.
        acquireBroadcastWakeLock();
        // Before the signal, so a takeover can't stop it again in between.
        bool held = false;
        {
            std::lock_guard<std::mutex> lock(ctx.mu);
            int64_t now = ctx.clockOp();
            if (!ctx.broadcastThawed) ctx.broadcastThawedAtMs = now;
            // A short one may come while a long one still runs, and must not cut it off.
            ctx.broadcastRefreezeAtMs = std::max(
                ctx.broadcastThawed ? ctx.broadcastRefreezeAtMs : 0, now + (ordered ? kOrderedBroadcastMs : kPlainBroadcastMs));
            ctx.broadcastThawed = true;
            clearVerifiedCleanLocked(ctx);
            held = targetPid > 0 && targetPid == ctx.heldPid;
            if (held) ctx.heldPid = -1;
        }
        if (held) {
            // The presses of the AYN button it slept through would open its panel now. Without it the broadcast goes on.
            ctx.killOp(targetPid, SIGKILL);
            requestStockSuppress(ctx);
        } else if (targetPid > 0) {
            ctx.killOp(targetPid, SIGCONT);
        }
        ctx.wakeLoop();
        return true;
    }
    // Refreeze immediately after low-priority receiver or safety timer, but only a panel that is taken over: before
    // setup is finished, and with the takeover off, stock is the one the AYN button opens.
    if (targetPid > 0 && suppressionOn) {
        ctx.killOp(targetPid, SIGSTOP);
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

/** Parses "<mode>,<keyFlag>" saved by recent apps; returns false when unset or invalid. */
bool parseRecentsFocusLock(const std::string& raw, std::string& mode, std::string& keyFlag) {
    if (raw.size() != 3 || raw[1] != ',') return false;
    if (raw[0] < '0' || raw[0] > '2') return false;
    if (raw[2] != '0' && raw[2] != '1') return false;
    mode.assign(1, raw[0]);
    keyFlag.assign(1, raw[2]);
    return true;
}

/** Restores the player's focus lock if Voimathor died while recent apps temporarily held it on top. */
void restoreRecentsFocusLock() {
    char saved[PROP_VALUE_MAX] = {};
    __system_property_get(kRecentsFocusLockProp, saved);
    std::string mode, keyFlag;
    if (!parseRecentsFocusLock(saved, mode, keyFlag)) return;
    runCommand({"/system/bin/setprop", kRecentsFocusLockProp, "0"}, 2'000);
    auto curMode = runCommand({"/system/bin/settings", "get", "system", "screen_focus_lock"}, 3'000);
    auto curKey = runCommand({"/system/bin/settings", "get", "system", "enable_system_key_focus_lock"}, 3'000);
    if (!curMode.completed || curMode.exitCode != 0 || !curKey.completed || curKey.exitCode != 0) return;
    std::string liveKey = trimString(curKey.output);
    if (trimString(curMode.output) != "1" || (liveKey != keyFlag && liveKey != "1")) return;
    LOGI("Restoring focus lock (%s, key=%s) after recent apps", mode.c_str(), keyFlag.c_str());
    runCommand({"/system/bin/settings", "put", "system", "screen_focus_lock", mode}, 3'000);
    if (liveKey != keyFlag) {
        runCommand({"/system/bin/settings", "put", "system", "enable_system_key_focus_lock", keyFlag}, 3'000);
    }
}

/** Parses "<float>" in [0.0, 0.99) saved before dimming the wallpaper; returns false when unset or invalid. */
bool parseWallpaperDim(const std::string& raw, std::string& out) {
    std::string s = trimString(raw);
    if (s.empty() || s.size() > 8) return false;
    char* end = nullptr;
    double v = std::strtod(s.c_str(), &end);
    if (!end || *end != '\0' || v < 0.0 || v >= 0.99) return false;
    out = s;
    return true;
}

/** Restores the player's wallpaper dim amount if Voimathor died or was uninstalled while holding it at 1.0. */
void restoreWallpaperDim() {
    char saved[PROP_VALUE_MAX] = {};
    __system_property_get(kWallpaperDimProp, saved);
    std::string dim;
    if (!parseWallpaperDim(saved, dim)) return;
    runCommand({"/system/bin/setprop", kWallpaperDimProp, ""}, 2'000);
    auto cur = runCommand({"/system/bin/cmd", "wallpaper", "get-dim-amount"}, 3'000);
    if (cur.completed && cur.exitCode == 0) {
        auto pos = cur.output.rfind(':');
        std::string tail = trimString(pos == std::string::npos ? cur.output : cur.output.substr(pos + 1));
        char* end = nullptr;
        double live = std::strtod(tail.c_str(), &end);
        if (end && *end == '\0' && live < 0.99) return;
    }
    LOGI("Restoring wallpaper dim amount (%s) after quiet Quickstep stop", dim.c_str());
    for (pid_t p : findPidsByCmdline("com.android.launcher3")) {
        kill(p, SIGKILL);
    }
    usleep(200'000);
    runCommand({"/system/bin/cmd", "wallpaper", "set-dim-amount", dim}, 3'000);
}

/** After an uninstall nobody else can take Voimathor's levels out of AYN's equalizer. Android starts its app again at once. */
void giveBackEqualizer(const std::string& appPkg) {
    char ours[PROP_VALUE_MAX] = {};
    __system_property_get(kEqualizerProp, ours);
    if (strcmp(ours, "1") != 0 || isPackageInstalledAndEnabled(appPkg)) return;
    runCommand({"/system/bin/setprop", kEqualizerProp, "0"}, 2'000);
    for (pid_t p : findPidsByCmdline(kEqualizerApp)) {
        LOGI("Restarting %s (%d) for its own equalizer", kEqualizerApp, p);
        kill(p, SIGKILL);
    }
}

/** One or two digits, as the app writes it. */
bool isChargingPowerLevel(const std::string& s) {
    return !s.empty() && s.size() <= 2 && s.find_first_not_of("0123456789") == std::string::npos;
}

/** After an uninstall nobody else turns off the Direct Power Supply that the charge limit turned on, and the battery never charges. */
void giveBackCharging(const std::string& appPkg) {
    char saved[PROP_VALUE_MAX] = {};
    __system_property_get(kChargeLimitProp, saved);
    const std::string level = saved;
    if (!isChargingPowerLevel(level) || isPackageInstalledAndEnabled(appPkg)) return;
    LOGI("Turning off the charge limit's Direct Power Supply (power level %s)", level.c_str());
    runCommand({"/system/bin/setprop", kChargeLimitProp, ""}, 2'000);
    runCommand({"/system/bin/settings", "put", "system", "is_charging_separation", "0"}, 3'000);
    if (level == "0") return;
    // Anything but 9 V, which is 0, was picked since and stays.
    auto live = runCommand({"/system/bin/settings", "get", "system", "charging_limit_power_limit"}, 3'000);
    if (!live.completed || live.exitCode != 0 || trimString(live.output) != "0") return;
    runCommand({"/system/bin/settings", "put", "system", "charging_limit_power_limit", level}, 3'000);
}

/** After an uninstall the battery would stop at 80 % for a limit that is gone. */
void giveBackChargeBox(const std::string& appPkg) {
    char ours[PROP_VALUE_MAX] = {};
    __system_property_get(kChargeBoxProp, ours);
    if (strcmp(ours, "1") != 0 || isPackageInstalledAndEnabled(appPkg)) return;
    LOGI("Unticking the 80 %% box of the charge limit");
    runCommand({"/system/bin/setprop", kChargeBoxProp, ""}, 2'000);
    runCommand({"/system/bin/settings", "put", "system", "percent_80_charge_limit", "0"}, 3'000);
}

void performStockRestore(DaemonContext& ctx, const char* reason) {
    std::string stockPkg;
    std::string appPkg;
    bool replacePreferred = true;
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        stockPkg = ctx.stockPkg;
        appPkg = ctx.appPkg;
        replacePreferred = ctx.replaceStockPreferred;
        ctx.broadcastThawed = false;
        ctx.broadcastRefreezeAtMs = 0;
        ctx.suppressionActive = false;
        clearVerifiedCleanLocked(ctx);
    }
    if (ctx.leaveStockAlone) {
        LOGI("Nothing to give back on this device (reason=%s)", reason);
        return;
    }
    LOGW("Executing ordered stock-restore checklist (reason=%s)", reason);

    // Step 1: Cancel broadcast safety timer & release wakelock.
    releaseBroadcastWakeLock();

    // Step 2: worker overlays are removed by the Java worker on client death.

    // Step 3: Read dual_screen_display_mode first, then write "0" (Dual-Screen).
    auto modeRes = runCommand({"/system/bin/settings", "get", "system", "dual_screen_display_mode"}, 3'000);
    bool modeReadOk = modeRes.completed && modeRes.exitCode == 0;
    std::string preRestoreMode = trimString(modeRes.output);
    // On a Lite whose firmware has no such key, Voimathor never set it either: create nothing there.
    const bool hasScreenModes = !isThorLite() || (modeReadOk && !preRestoreMode.empty() && preRestoreMode != "null");
    if (hasScreenModes) {
        runCommand({"/system/bin/settings", "put", "system", "dual_screen_display_mode", "0"}, 3'000);
    }

    // Step 4 (Voimathor focus-lock fix): Reset focus-lock ONLY when pre-restore mode was single-screen.
    if (shouldResetFocusLockOnRestore(modeReadOk, preRestoreMode)) {
        LOGI("Pre-restore mode was single-screen (%s); resetting focus lock", preRestoreMode.c_str());
        runCommand({"/system/bin/settings", "put", "system", "enable_system_key_focus_lock", "0"}, 3'000);
        runCommand({"/system/bin/settings", "put", "system", "screen_focus_lock", "0"}, 3'000);
    } else {
        LOGI("Pre-restore mode was not single-screen (ok=%d, %s); preserving focus lock",
             modeReadOk ? 1 : 0, preRestoreMode.c_str());
        restoreRecentsFocusLock();
    }
    restoreWallpaperDim();

    // Step 5: Restore touch input.
    if (hasScreenModes) runCommand({"/system/bin/setprop", kAllowedWritableProp, "0,0"}, 2'000);

    // Before the equalizer, which restarts the app of AYN's that acts on these settings.
    giveBackChargeBox(appPkg);
    giveBackCharging(appPkg);

    // Step 6: OS theme overlay dropped in Voimathor.

    // Step 7: Re-enable stock AYN assistant on disk, kill stopped/suppressed PID if present, and start TccServices.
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

    giveBackEqualizer(appPkg);
}

bool isStockTccServicesRunning(DaemonContext& ctx) {
    std::string stockPkg;
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        stockPkg = ctx.stockPkg;
    }
    return isTccServicesRunning(stockPkg);
}

/** Whether [dump], of `dumpsys activity broadcasts`, has a broadcast that is with [pkg] now. Finished ones have no curApp. */
bool isBroadcastWith(const std::string& dump, const std::string& pkg) {
    const std::string key = "curApp=ProcessRecord{";
    for (size_t pos = dump.find(key); pos != std::string::npos; pos = dump.find(key, pos + key.size())) {
        std::string record = dump.substr(pos, dump.find('}', pos) - pos);
        if (record.find(":" + pkg + "/") != std::string::npos) return true;
    }
    return false;
}

bool doesBroadcastWaitForStock(DaemonContext& ctx) {
    std::string stockPkg;
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        stockPkg = ctx.stockPkg;
    }
    // The whole list is larger than what runCommand keeps.
    auto res = runCommand({"/system/bin/sh", "-c", "dumpsys activity broadcasts | grep curApp="}, 2'000);
    return isBroadcastWith(res.output, stockPkg);
}

bool takeOverStock(DaemonContext& ctx, uint64_t epoch) {
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        ctx.takeoverRunning = true;
    }
    bool ok = ctx.suppressOp(ctx, epoch);
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        ctx.takeoverRunning = false;
        ctx.loosePid = -1;
        ctx.heldPid = -1;
    }
    ctx.wakeLoop();  // There is another process to watch.
    return ok;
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
                   ctx.verifyRequested || ctx.bootCheckRequested;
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
            ctx.bootCheckRequested = false;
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
            bool ok = allowed && takeOverStock(ctx, epoch);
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
            uint64_t gen = ctx.stockVerifyGeneration;
            pid_t checkPid = ctx.cachedStockPid;
            std::string stockPkg = ctx.stockPkg;
            bool allowed = ctx.suppressionActive && ctx.replaceStockPreferred && !ctx.broadcastThawed;
            lock.unlock();
            bool tccRunning = allowed && ctx.tccRunningOp(ctx);
            if (tccRunning) {
                {
                    std::lock_guard<std::mutex> clearLock(ctx.mu);
                    clearVerifiedCleanLocked(ctx);
                    noteStockReturnLocked(ctx, StockReturn::ServiceStarted);
                }
                LOGW("TccServices reappeared after broadcast refreeze; re-suppressing");
                takeOverStock(ctx, epoch);
                lock.lock();
            } else if (allowed) {
                bool pidStopped = checkPid > 0 &&
                                  ctx.readProcCmdlineOp(checkPid) == stockPkg &&
                                  ctx.readProcStateOp(checkPid) == 'T';
                int64_t verifiedAt = pidStopped ? ctx.clockOp() : 0;
                lock.lock();
                if (pidStopped &&
                    ctx.stockVerifyGeneration == gen &&
                    ctx.stockEpoch.load() == epoch &&
                    ctx.suppressionActive && ctx.replaceStockPreferred && !ctx.broadcastThawed &&
                    ctx.cachedStockPid == checkPid) {
                    ctx.verifiedCleanPid = checkPid;
                    ctx.verifiedCleanAtMs = verifiedAt;
                } else if (!pidStopped && ctx.stockVerifyGeneration == gen) {
                    clearVerifiedCleanLocked(ctx);
                }
            } else {
                lock.lock();
            }
            ctx.verifyDone++;
            ctx.cv.notify_all();
        }

        if (ctx.bootCheckRequested) {
            ctx.bootCheckRequested = false;
            uint64_t epoch = ctx.stockEpoch.load();
            bool allowed = ctx.suppressionActive && ctx.replaceStockPreferred && !ctx.broadcastThawed;
            lock.unlock();
            if (allowed && ctx.broadcastWaitsOp(ctx)) {
                // Android goes on to the next app as soon as this process ends.
                LOGI("Android's start waits for the stopped stock assistant; replacing it");
                takeOverStock(ctx, epoch);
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
        // Said again while it is on, as with every press of the AYN button: look now, also in the middle of a pause.
        const bool again = active && ctx.suppressionActive;
        ctx.suppressionActive = active;
        if (active && ctx.interactive && ctx.controlFd >= 0) {
            ctx.nextStockCheckAtMs = nowMonotonicMs() + (again ? 0 : kStockMonitorIntervalMs);
            if (again) ctx.takeoverPauseUntilMs = 0;
        } else {
            ctx.nextStockCheckAtMs = 0;
        }
        if (!active) {
            ctx.broadcastThawed = false;
            ctx.broadcastRefreezeAtMs = 0;
            clearVerifiedCleanLocked(ctx);
        }
    }
    if (!active) {
        releaseBroadcastWakeLock();
    }
    ctx.wakeLoop();
}

#include "voima_panel_keyboard.h"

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
            if (!r.readString(appPkg) || !r.readString(stockPkg) ||
                !r.readBool(replaceStock)) {
                sendResponse(fd, reqId, kStatusBadRequest, reply);
                return;
            }
            // Accept optional trailing reserved byte (legacy osThemeActive) for live-upgrade compatibility.
            if (r.pos < r.size) {
                bool reserved = false;
                if (!r.readBool(reserved) || r.pos != r.size) {
                    sendResponse(fd, reqId, kStatusBadRequest, reply);
                    return;
                }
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
                if (ctx.stockPkg != stockPkg) {
                    ctx.stockPkg = stockPkg;
                    ctx.cachedStockPid = -1;
                    clearVerifiedCleanLocked(ctx);
                }
                ctx.replaceStockPreferred = replaceStock;
                if (!replaceStock) {
                    clearVerifiedCleanLocked(ctx);
                }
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
            appendString(reply, ctx.installId);  // An app that doesn't know it stops reading at the version.
            sendResponse(fd, reqId, kStatusOk, reply);
            return;
        }
        case kOpUpdateWatchdogState: {
            bool replaceStock = true;
            if (!r.readBool(replaceStock)) {
                sendResponse(fd, reqId, kStatusBadRequest, reply);
                return;
            }
            // Accept optional trailing reserved byte (legacy osThemeActive) for live-upgrade compatibility.
            if (r.pos < r.size) {
                bool reserved = false;
                if (!r.readBool(reserved) || r.pos != r.size) {
                    sendResponse(fd, reqId, kStatusBadRequest, reply);
                    return;
                }
            }
            {
                std::lock_guard<std::mutex> lock(ctx.mu);
                ctx.replaceStockPreferred = replaceStock;
                if (!replaceStock) {
                    clearVerifiedCleanLocked(ctx);
                }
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
                        // Nothing looked during the sleep.
                        ctx.nextStockCheckAtMs = nowMonotonicMs();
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
            std::string content;
            ReadFileResult res = ctx.readFileOp(ctx, path, content, kMaxReadFileBytes);
            if (res == ReadFileResult::Forbidden) {
                sendResponse(fd, reqId, kStatusForbidden, reply);
                return;
            }
            if (res != ReadFileResult::Ok) {
                sendResponse(fd, reqId, kStatusIoError, reply);
                return;
            }
            appendString(reply, trimString(content));
            sendResponse(fd, reqId, kStatusOk, reply);
            return;
        }
        case kOpReadFilesBatch: {
            int32_t count = 0;
            if (!r.readI32(count) || count < 0 || count > kMaxBatchReadCount) {
                sendResponse(fd, reqId, kStatusBadRequest, reply);
                return;
            }
            std::vector<std::string> paths;
            paths.reserve(static_cast<size_t>(count));
            for (int32_t i = 0; i < count; ++i) {
                std::string p;
                if (!r.readString(p)) {
                    sendResponse(fd, reqId, kStatusBadRequest, reply);
                    return;
                }
                paths.push_back(std::move(p));
            }
            std::string content;
            for (const auto& p : paths) {
                ReadFileResult res = ctx.readFileOp(ctx, p, content, kMaxReadFileBytes);
                if (res == ReadFileResult::Ok) {
                    appendU8(reply, 1);
                    appendString(reply, trimString(content));
                } else {
                    appendU8(reply, 0);
                    appendString(reply, "");
                }
            }
            sendResponse(fd, reqId, kStatusOk, reply);
            return;
        }
        case kOpSamplePower: {
            auto readPathList = [&r](std::vector<std::string>& out) -> bool {
                int32_t n = 0;
                if (!r.readI32(n) || n < 0 || n > kMaxSampleZonesPerGroup) return false;
                out.reserve(static_cast<size_t>(n));
                for (int32_t i = 0; i < n; ++i) {
                    std::string p;
                    if (!r.readString(p)) return false;
                    out.push_back(std::move(p));
                }
                return true;
            };

            std::string gpuBusyPath;
            std::vector<std::string> cpuZones, gpuZones, battZones, skinZones;
            std::string fanDutyPath;
            bool readProcStat = false;
            if (!r.readString(gpuBusyPath) ||
                !readPathList(cpuZones) ||
                !readPathList(gpuZones) ||
                !readPathList(battZones) ||
                !readPathList(skinZones) ||
                !r.readString(fanDutyPath) ||
                !r.readBool(readProcStat)) {
                sendResponse(fd, reqId, kStatusBadRequest, reply);
                return;
            }

            std::string content;
            int32_t gpuBusy = -1;
            if (!gpuBusyPath.empty() &&
                ctx.readFileOp(ctx, gpuBusyPath, content, kMaxReadFileBytes) == ReadFileResult::Ok) {
                int32_t v = 0;
                if (parseLeadingInt(content, v)) {
                    gpuBusy = std::max<int32_t>(0, std::min<int32_t>(100, v));
                }
            }

            auto hottestMilliC = [&](const std::vector<std::string>& zones) -> int32_t {
                bool found = false;
                int32_t maxMilli = INT32_MIN;
                for (const auto& z : zones) {
                    if (z.empty()) continue;
                    if (ctx.readFileOp(ctx, z, content, kMaxReadFileBytes) != ReadFileResult::Ok) continue;
                    int32_t raw = 0;
                    int32_t milli = 0;
                    if (!parseExactInt32(content, raw) || !parseThermalMilliC(raw, milli)) continue;
                    if (!found || milli > maxMilli) {
                        maxMilli = milli;
                        found = true;
                    }
                }
                return found ? maxMilli : INT32_MIN;
            };

            // Compared in one unit after each reading is checked, as ThermalZones does: a sensor stuck at 9999999
            // would otherwise be the hottest one.
            auto hottestC = [&](const std::vector<std::string>& zones) -> int32_t {
                int32_t milli = hottestMilliC(zones);
                return milli == INT32_MIN ? milli : milli / 1000;
            };

            int32_t cpuC = hottestC(cpuZones);
            int32_t gpuC = hottestC(gpuZones);
            int32_t battMilliC = hottestMilliC(battZones);
            int32_t skinMilliC = hottestMilliC(skinZones);

            int32_t fanDuty = -1;
            if (!fanDutyPath.empty() &&
                ctx.readFileOp(ctx, fanDutyPath, content, kMaxReadFileBytes) == ReadFileResult::Ok) {
                int32_t d = 0;
                if (parseExactInt32(content, d) && d >= 0) {
                    fanDuty = d;
                }
            }

            std::vector<CpuCoreStat> cores;
            if (readProcStat &&
                ctx.readFileOp(ctx, "/proc/stat", content, kMaxReadFileBytes) == ReadFileResult::Ok) {
                cores = parseProcStatCores(content);
            }

            reply.reserve(28 + cores.size() * 20);
            appendI32(reply, gpuBusy);
            appendI32(reply, cpuC);
            appendI32(reply, gpuC);
            appendI32(reply, battMilliC);
            appendI32(reply, skinMilliC);
            appendI32(reply, fanDuty);
            appendI32(reply, static_cast<int32_t>(cores.size()));
            for (const auto& c : cores) {
                appendI32(reply, c.cpuId);
                appendI64(reply, c.busy);
                appendI64(reply, c.total);
            }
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
            if (key != kAllowedWritableProp && key != kEqualizerProp && key != kRecentsFocusLockProp && key != kWallpaperDimProp &&
                key != kChargeLimitProp && key != kChargeBoxProp) {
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
            bool ordered = true;
            if (!frozen && !r.readBool(ordered)) {
                sendResponse(fd, reqId, kStatusBadRequest, reply);
                return;
            }
            bool ok = setStockFrozenForBroadcast(ctx, frozen, ordered);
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
            int32_t returns = 0;
            int32_t lastReturnS = 0;
            StockReturn lastReturn = StockReturn::None;
            {
                std::lock_guard<std::mutex> lock(ctx.mu);
                returns = ctx.stockReturns;
                lastReturn = ctx.lastStockReturn;
                if (returns > 0) lastReturnS = static_cast<int32_t>((nowMonotonicMs() - ctx.lastStockReturnAtMs) / 1'000);
                stockPid = static_cast<int32_t>(ctx.cachedStockPid);
                suppression = ctx.suppressionActive;
                interactive = ctx.interactive;
            }
            appendI32(reply, static_cast<int32_t>(getpid()));
            appendI32(reply, stockPid);
            appendU8(reply, suppression ? 1 : 0);
            appendU8(reply, interactive ? 1 : 0);
            // An app that doesn't know these stops reading before them.
            appendI32(reply, returns);
            appendI32(reply, lastReturnS);
            appendU8(reply, static_cast<uint8_t>(lastReturn));
            sendResponse(fd, reqId, kStatusOk, reply);
            return;
        }
        case kOpShutdown: {
            sendResponse(fd, reqId, kStatusOk, reply);
            ctx.shutdownRequested.store(true);
            ctx.wakeLoop();
            return;
        }
        case kOpIsAynButtonDown: {
            appendU8(reply, isAynButtonDown() ? 1 : 0);
            sendResponse(fd, reqId, kStatusOk, reply);
            return;
        }
        case kOpOpenKeyboard:
            runKeyboard(ctx, fd, reqId, payload);  // Answers once the devices exist, then keeps the connection.
            return;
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
        case kOpOpenKeyboard:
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
    if (ctx.suppressionActive && !ctx.broadcastThawed) consider(ctx.bootCheckAtMs);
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

/**
 * Looks every 5 s, and at once when the process ended ([watchStock]), after a wake and with a press of the AYN button, while the
 * app is connected and the screen is on. AYN's app gets its panel ready once, as its process starts. The process that a takeover
 * leaves behind was started without one, so when something wakes it, it is only stopped again. Another process has one, and is taken over.
 */
void checkForStockReturn(DaemonContext& ctx, int64_t now) {
    std::string stockPkg;
    pid_t cachedPid = -1;
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        if (ctx.controlFd < 0 || !ctx.interactive || !ctx.suppressionActive || ctx.nextStockCheckAtMs <= 0 ||
            now < ctx.nextStockCheckAtMs) return;
        ctx.nextStockCheckAtMs = now + kStockMonitorIntervalMs;
        if (!ctx.replaceStockPreferred) return;  // Then it is the panel the player wants.
        // One that is being suppressed is on its way, and a second round would kill the process the first waits for.
        if (ctx.takeoverRunning || ctx.suppressDone < ctx.suppressRequested) return;
        stockPkg = ctx.stockPkg;
        cachedPid = ctx.cachedStockPid;
    }

    if (cachedPid > 0 && ctx.readProcCmdlineOp(cachedPid) == stockPkg) {
        char state = ctx.readProcStateOp(cachedPid);
        if (state == 'T' || state == '\0') return;
        std::lock_guard<std::mutex> lock(ctx.mu);
        // For a broadcast it has to run. The refreeze stops it.
        if (ctx.broadcastThawed || !ctx.suppressionActive || !ctx.replaceStockPreferred || ctx.cachedStockPid != cachedPid) return;
        LOGW("Stock assistant was woken; stopping it again");
        ctx.killOp(cachedPid, SIGSTOP);
        clearVerifiedCleanLocked(ctx);
        noteStockReturnLocked(ctx, StockReturn::RunsAgain);
        ctx.verifyRequested = true;  // Its service may have been started.
        ctx.cv.notify_all();
        return;
    }

    auto pids = ctx.findPidsOp(stockPkg);
    bool takeOver = false;
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        if (!ctx.suppressionActive || !ctx.replaceStockPreferred) return;
        if (now >= ctx.takeoverPauseUntilMs) {
            takeOver = true;
            clearVerifiedCleanLocked(ctx);
            if (ctx.lastEscapeAtMs > 0 && (now - ctx.lastEscapeAtMs) >= kEscapeResetMs) ctx.escapeBackoffIndex = 0;
            ctx.takeoverPauseUntilMs = now + kEscapeBackoffMs[ctx.escapeBackoffIndex];
            ctx.nextStockCheckAtMs = std::min(ctx.nextStockCheckAtMs, ctx.takeoverPauseUntilMs);
            if (ctx.escapeBackoffIndex < kEscapeBackoffLast) ctx.escapeBackoffIndex++;
            noteStockReturnLocked(ctx, pids.empty() ? StockReturn::NoProcess : StockReturn::NewProcess);
            ctx.lastEscapeAtMs = now;
        } else {
            // Each takeover kills a process, so this one waits, but not with both panels answering the button.
            pid_t pid = pids.empty() ? -1 : pids[0];
            if (pid != ctx.loosePid) {
                ctx.loosePid = pid;
                ctx.looseSinceMs = now;
            } else if (pid > 0 && pid != ctx.heldPid && !ctx.broadcastThawed && now - ctx.looseSinceMs >= kLooseProcessMs) {
                ctx.killOp(pid, SIGSTOP);
                ctx.heldPid = pid;
            }
            int64_t next = ctx.heldPid == pid && pid > 0 ? kStockMonitorIntervalMs : kLooseProcessMs;
            ctx.nextStockCheckAtMs = std::min(now + next, ctx.takeoverPauseUntilMs);
        }
    }
    if (!takeOver) return;
    LOGW("Stock assistant is back (%s); taking it over", pids.empty() ? "its process ended" : "a new process");
    requestStockSuppress(ctx);
}

/**
 * The descriptor that wakes the loop when the process that was taken over ends, or -1. Android starts another right away, and
 * the sooner its takeover begins the less of a panel it gets to have. None while the screen is off, nor during a takeover, which
 * ends processes itself. Without `pidfd_open` in the kernel the 5 s check finds it.
 */
int watchStock(DaemonContext& ctx) {
    std::lock_guard<std::mutex> lock(ctx.mu);
    const bool wanted = ctx.controlFd >= 0 && ctx.interactive && ctx.suppressionActive && !ctx.takeoverRunning &&
                        ctx.suppressDone >= ctx.suppressRequested;
    const pid_t pid = wanted ? ctx.cachedStockPid : -1;
    if (pid == ctx.watchedPid) return ctx.stockWatchFd;
    if (ctx.stockWatchFd >= 0) close(ctx.stockWatchFd);
    ctx.stockWatchFd = -1;
    ctx.watchedPid = pid;
    if (pid > 0) ctx.stockWatchFd = static_cast<int>(syscall(kPidfdOpen, pid, 0));
    return ctx.stockWatchFd;
}

// [ctx.watchedPid] stays, so the same one isn't watched again.
void onStockEnded(DaemonContext& ctx, int64_t now) {
    std::lock_guard<std::mutex> lock(ctx.mu);
    if (ctx.stockWatchFd >= 0) close(ctx.stockWatchFd);
    ctx.stockWatchFd = -1;
    if (ctx.nextStockCheckAtMs > 0) ctx.nextStockCheckAtMs = now;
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

    // 2. A broadcast whose end the app didn't tell.
    bool needSafetyRefreeze = false;
    int64_t thawedForMs = 0;
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        if (ctx.broadcastThawed && ctx.broadcastRefreezeAtMs > 0 && now >= ctx.broadcastRefreezeAtMs) {
            needSafetyRefreeze = true;
            thawedForMs = now - ctx.broadcastThawedAtMs;
        }
    }
    if (needSafetyRefreeze) {
        if (thawedForMs >= kOrderedBroadcastMs) LOGW("Stock refrozen after %lld ms: no word that the broadcast is through", static_cast<long long>(thawedForMs));
        setStockFrozenForBroadcast(ctx, true);
    }

    // Android's start, which must not wait for a stopped stock assistant.
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        if (ctx.bootCheckAtMs > 0 && now >= ctx.bootCheckAtMs && ctx.suppressionActive && !ctx.broadcastThawed) {
            ctx.bootCheckAtMs = now < kBootBroadcastMs ? now + kBootCheckIntervalMs : 0;
            ctx.bootCheckRequested = true;
            ctx.cv.notify_all();
        }
    }

    // 3. The stock panel that came back.
    checkForStockReturn(ctx, now);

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
        if (arg == "--thor-os-socket") {
            kSocketName = "thor_os_voima_helper_v1";
        } else if (arg == "--leave-stock-alone") {
            ctx.leaveStockAlone = true;
        } else if (arg.rfind("--app-pkg=", 0) == 0) {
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
        } else if (arg.rfind("--install=", 0) == 0) {
            ctx.installId = arg.substr(10);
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
    ctx.leaveStockAlone = isRetroidDuo();
    if (ctx.startedAtMs < kBootBroadcastMs) ctx.bootCheckAtMs = ctx.startedAtMs + kBootCheckIntervalMs;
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

    removeKeyMap();  // A daemon that was killed with the keyboard open left it.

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

        const size_t stockAt = pfds.size();
        const int stockFd = watchStock(ctx);
        if (stockFd >= 0) pfds.push_back({stockFd, POLLIN, 0});

        int timeoutMs = computePollTimeoutMs(ctx, nowMonotonicMs());
        int pr = poll(pfds.data(), static_cast<nfds_t>(pfds.size()), timeoutMs);
        if (pr < 0) {
            if (errno == EINTR) continue;
            LOGE("poll() error: %s", strerror(errno));
            break;
        }

        if (stockFd >= 0 && pfds[stockAt].revents != 0) onStockEnded(ctx, nowMonotonicMs());

        // Drain wake eventfd.
        if (pfds[1].revents & POLLIN) {
            uint64_t val = 0;
            while (read(ctx.wakeFd, &val, sizeof(val)) > 0) {}
        }

        // Handle the persistent control socket before accepting new connections, so a stale hangup
        // is processed while its socket is still the registered one. The generation guard covers the
        // remaining case of the socket being replaced before this event is dispatched.
        if (ctrlFd >= 0) {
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
                    bool adopted = false;
                    {
                        std::lock_guard<std::mutex> lock(ctx.mu);
                        adopted = (ctx.controlFd == cfd);
                    }
                    if (!adopted) {
                        close(cfd);
                    }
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
        if (ctx.keyboardFd >= 0) shutdown(ctx.keyboardFd, SHUT_RDWR);  // An open keyboard ends here.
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
    if (ctx.stockWatchFd >= 0) close(ctx.stockWatchFd);
    close(ctx.wakeFd);
    close(listenFd);
    LOGI("VoimaPanelDaemon exiting cleanly");
    return 0;
}
