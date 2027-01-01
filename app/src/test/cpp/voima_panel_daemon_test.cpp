// Host test for voima_panel_daemon.cpp: built as a static x86_64 NDK binary and run by DaemonNativeTest.
// It includes the daemon source so it exercises the real functions, with fake stock operations.

// Android's commands and properties, which this computer doesn't have.
#include <sys/system_properties.h>
#include <unistd.h>
static int fakeExecv(const char* path, char* const argv[]);
static int fakePropertyGet(const char* name, char* value);

#define main voima_panel_daemon_main
#define execv fakeExecv
#define __system_property_get fakePropertyGet
#include "../../main/cpp/voima_panel_daemon.cpp"
#undef __system_property_get
#undef execv
#undef main

// The input library with a fake ioctl: a real event node needs root.
#include <jni.h>
#include <linux/input.h>
#include <sys/ioctl.h>
static int fakeIoctl(int fd, unsigned long request, void* arg);
#define ioctl fakeIoctl
#include "../../main/cpp/voima_input.cpp"
#undef ioctl

#include <cstdarg>

int logLines = 0;

extern "C" int __android_log_print(int, const char*, const char*, ...) { return ++logLines; }

namespace {

int failures = 0;

#define CHECK(cond)                                                          \
    do {                                                                     \
        if (!(cond)) {                                                       \
            fprintf(stderr, "FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond);  \
            ++failures;                                                      \
        }                                                                    \
    } while (0)

// ---- Fake stock operations (function pointers, so state is global) ----

struct Fakes {
    std::mutex mu;
    std::condition_variable cv;
    std::vector<std::string> log;
    bool suppressBlocks = false;   // Suppress waits until released or cancelled.
    bool releaseSuppress = false;
    bool suppressRunning = false;
    bool suppressReturns = true;
    bool resumeReturns = true;
    bool tccRunning = false;
    int tccDelayMs = 0;
    bool broadcastWaits = false;
    std::thread::id tccThread;

    int64_t fakeNowMs = 10'000;
    std::unordered_map<pid_t, std::pair<std::string, char>> fakeProcs;
    int findPidsCalls = 0;
    int tccCalls = 0;
    bool tccBlocks = false;
    bool releaseTcc = false;
    bool tccEntered = false;
} fakes;

void record(const std::string& s) {
    std::lock_guard<std::mutex> l(fakes.mu);
    fakes.log.push_back(s);
    fakes.cv.notify_all();
}

bool fakeSuppress(DaemonContext& ctx, uint64_t epoch) {
    record("suppress-start");
    std::unique_lock<std::mutex> l(fakes.mu);
    fakes.suppressRunning = true;
    fakes.cv.notify_all();
    bool cancelled = false;
    bool timedOut = false;
    int64_t deadline = nowMonotonicMs() + 3'000;  // A missed cancellation fails the test, never hangs it.
    while (fakes.suppressBlocks && !fakes.releaseSuppress) {
        if (ctx.stockEpoch.load() != epoch) {
            cancelled = true;
            break;
        }
        if (nowMonotonicMs() > deadline) {
            timedOut = true;
            break;
        }
        fakes.cv.wait_for(l, std::chrono::milliseconds(5));
    }
    fakes.suppressRunning = false;
    fakes.log.push_back(cancelled ? "suppress-cancelled" : (timedOut ? "suppress-timeout" : "suppress-end"));
    fakes.cv.notify_all();
    return !cancelled && fakes.suppressReturns;
}

bool fakeResume(DaemonContext&) {
    record("resume");
    std::lock_guard<std::mutex> l(fakes.mu);
    return fakes.resumeReturns;
}

void fakeRestore(DaemonContext&, const char* reason) {
    record(std::string("restore:") + reason);
}

bool fakeTccRunning(DaemonContext&) {
    sleepMs(fakes.tccDelayMs);
    std::unique_lock<std::mutex> l(fakes.mu);
    fakes.tccThread = std::this_thread::get_id();
    fakes.tccCalls++;
    fakes.tccEntered = true;
    fakes.log.push_back("tcc-check");
    fakes.cv.notify_all();
    int64_t deadline = nowMonotonicMs() + 3'000;
    while (fakes.tccBlocks && !fakes.releaseTcc) {
        if (nowMonotonicMs() > deadline) break;
        fakes.cv.wait_for(l, std::chrono::milliseconds(5));
    }
    return fakes.tccRunning;
}

int64_t fakeClock() {
    std::lock_guard<std::mutex> l(fakes.mu);
    return fakes.fakeNowMs;
}

std::string fakeReadProcCmdline(pid_t pid) {
    std::lock_guard<std::mutex> l(fakes.mu);
    auto it = fakes.fakeProcs.find(pid);
    return (it == fakes.fakeProcs.end()) ? std::string{} : it->second.first;
}

char fakeReadProcState(pid_t pid) {
    std::lock_guard<std::mutex> l(fakes.mu);
    auto it = fakes.fakeProcs.find(pid);
    return (it == fakes.fakeProcs.end()) ? '\0' : it->second.second;
}

std::vector<pid_t> fakeFindPids(const std::string& target) {
    std::lock_guard<std::mutex> l(fakes.mu);
    fakes.findPidsCalls++;
    std::vector<pid_t> out;
    for (const auto& kv : fakes.fakeProcs) {
        if (kv.second.first == target) out.push_back(kv.first);
    }
    std::sort(out.begin(), out.end());
    return out;
}

int fakeKillPid(pid_t pid, int sig) {
    std::lock_guard<std::mutex> l(fakes.mu);
    auto it = fakes.fakeProcs.find(pid);
    if (it == fakes.fakeProcs.end()) return -1;
    if (sig == SIGSTOP) it->second.second = 'T';
    else if (sig == SIGCONT) it->second.second = 'S';
    else if (sig == SIGKILL) fakes.fakeProcs.erase(it);
    return 0;
}

bool fakeBroadcastWaits(DaemonContext&) {
    record("broadcast-check");
    std::lock_guard<std::mutex> l(fakes.mu);
    return fakes.broadcastWaits;
}

void resetFakes() {
    std::lock_guard<std::mutex> l(fakes.mu);
    fakes.log.clear();
    fakes.suppressBlocks = false;
    fakes.releaseSuppress = false;
    fakes.suppressRunning = false;
    fakes.suppressReturns = true;
    fakes.resumeReturns = true;
    fakes.tccRunning = false;
    fakes.tccDelayMs = 0;
    fakes.broadcastWaits = false;
    fakes.fakeNowMs = 10'000;
    fakes.fakeProcs.clear();
    fakes.findPidsCalls = 0;
    fakes.tccCalls = 0;
    fakes.tccBlocks = false;
    fakes.releaseTcc = false;
    fakes.tccEntered = false;
}

std::vector<std::string> logSnapshot() {
    std::lock_guard<std::mutex> l(fakes.mu);
    return fakes.log;
}

bool waitForLog(const std::string& entry, int timeoutMs = 5'000) {
    std::unique_lock<std::mutex> l(fakes.mu);
    return fakes.cv.wait_for(l, std::chrono::milliseconds(timeoutMs), [&]() {
        return std::find(fakes.log.begin(), fakes.log.end(), entry) != fakes.log.end();
    });
}

int countLog(const std::string& entry) {
    auto log = logSnapshot();
    return static_cast<int>(std::count(log.begin(), log.end(), entry));
}

// A context with fake ops, a wake eventfd, suppression on, and its stock worker running.
struct Harness {
    DaemonContext ctx;
    std::thread worker;

    Harness() {
        resetFakes();
        ctx.suppressOp = fakeSuppress;
        ctx.resumeOp = fakeResume;
        ctx.restoreOp = fakeRestore;
        ctx.tccRunningOp = fakeTccRunning;
        ctx.broadcastWaitsOp = fakeBroadcastWaits;
        ctx.stockPkg = "com.example.nonexistent.stock";
        ctx.wakeFd = eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
        ctx.suppressionActive = true;
        worker = std::thread(runStockWorker, std::ref(ctx));
    }

    ~Harness() {
        {
            std::lock_guard<std::mutex> lock(ctx.mu);
            ctx.stockWorkerStop = true;
            ctx.stockEpoch.fetch_add(1);
            ctx.cv.notify_all();
        }
        {
            std::lock_guard<std::mutex> l(fakes.mu);
            fakes.releaseSuppress = true;
            fakes.releaseTcc = true;
            fakes.cv.notify_all();
        }
        worker.join();
        close(ctx.wakeFd);
    }
};

void blockSuppress() {
    std::lock_guard<std::mutex> l(fakes.mu);
    fakes.suppressBlocks = true;
}

void releaseSuppress() {
    std::lock_guard<std::mutex> l(fakes.mu);
    fakes.releaseSuppress = true;
    fakes.cv.notify_all();
}

// ---- Finding 9: focus lock is reset only for a clean read of exactly 1 or 2 ----

void testFocusLockResetNeedsCleanSingleScreenRead() {
    CHECK(shouldResetFocusLockOnRestore(true, "1"));
    CHECK(shouldResetFocusLockOnRestore(true, " 2\n"));
    CHECK(!shouldResetFocusLockOnRestore(true, "0"));
    CHECK(!shouldResetFocusLockOnRestore(true, ""));
    CHECK(!shouldResetFocusLockOnRestore(true, "null"));
    CHECK(!shouldResetFocusLockOnRestore(true, "3"));
    CHECK(!shouldResetFocusLockOnRestore(true, "Error: java.lang.SecurityException: denied"));
    CHECK(!shouldResetFocusLockOnRestore(true, "1\nWARNING: linker: something"));
    CHECK(!shouldResetFocusLockOnRestore(false, "1"));
    CHECK(!shouldResetFocusLockOnRestore(false, "2"));
}

// ---- Finding 8: a stale disconnect never closes the newer registration ----

std::vector<uint8_t> registerPayload() {
    std::vector<uint8_t> p;
    appendString(p, "fi.voima.thor");
    appendString(p, "com.odin.dualscreen.assistant");
    appendU8(p, 1);
    return p;
}

void testStaleDisconnectIgnoredAfterReRegistration() {
    DaemonContext ctx;
    ctx.wakeFd = eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
    int a[2], b[2];
    CHECK(socketpair(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK | SOCK_CLOEXEC, 0, a) == 0);
    CHECK(socketpair(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK | SOCK_CLOEXEC, 0, b) == 0);

    handleRequest(ctx, a[0], true, kOpRegisterClient, 1, registerPayload());
    uint64_t oldGen = ctx.controlGeneration;
    handleRequest(ctx, b[0], true, kOpRegisterClient, 2, registerPayload());
    uint64_t newGen = ctx.controlGeneration;
    CHECK(newGen != oldGen);
    CHECK(ctx.controlFd == b[0]);

    // The old socket's hangup, dispatched after the new registration, changes nothing.
    CHECK(!onControlDisconnected(ctx, nowMonotonicMs(), a[0], oldGen));
    CHECK(ctx.controlFd == b[0]);
    CHECK(ctx.disconnectedAtMs == 0);
    CHECK(fcntl(b[0], F_GETFD) != -1);  // Still open.

    // Same descriptor number but an older generation (fd reuse) is also stale.
    CHECK(!onControlDisconnected(ctx, nowMonotonicMs(), b[0], oldGen));
    CHECK(ctx.controlFd == b[0]);

    // The current registration's hangup is processed.
    CHECK(onControlDisconnected(ctx, nowMonotonicMs(), b[0], newGen));
    CHECK(ctx.controlFd == -1);
    CHECK(ctx.disconnectedAtMs > 0);

    close(a[1]);
    close(b[1]);
    close(ctx.wakeFd);
}

// ---- Findings 4 / 5 / 3: one serialized owner for suppress / resume / restore ----

void testRestoreCancelsInFlightSuppressAndRunsAfterIt() {
    Harness h;
    blockSuppress();
    requestStockSuppress(h.ctx);
    CHECK(waitForLog("suppress-start"));

    requestStockRestore(h.ctx, "crash");
    CHECK(waitForLog("restore:crash"));
    auto log = logSnapshot();
    // The restore ran only after the in-flight attempt had stopped.
    auto cancelled = std::find(log.begin(), log.end(), "suppress-cancelled");
    auto restore = std::find(log.begin(), log.end(), "restore:crash");
    CHECK(cancelled != log.end());
    CHECK(cancelled < restore);
    // The worker asks the main loop to exit once the restore has finished.
    for (int i = 0; i < 200 && !h.ctx.shutdownRequested.load(); ++i) sleepMs(5);
    CHECK(h.ctx.shutdownRequested.load());

    // After a restore, stock belongs to the system: later suppressions are refused.
    CHECK(!suppressStockAndWait(h.ctx));
    CHECK(countLog("suppress-start") == 1);
    // Only one restore, however often it is requested.
    requestStockRestore(h.ctx, "again");
    sleepMs(50);
    CHECK(countLog("restore:again") == 0);
}

void testTurningSuppressionOffResumesStockAfterInFlightSuppress() {
    Harness h;
    blockSuppress();
    requestStockSuppress(h.ctx);
    CHECK(waitForLog("suppress-start"));

    setSuppressionActive(h.ctx, false);
    CHECK(resumeStockAndWait(h.ctx));
    auto log = logSnapshot();
    auto cancelled = std::find(log.begin(), log.end(), "suppress-cancelled");
    auto resume = std::find(log.begin(), log.end(), "resume");
    CHECK(cancelled != log.end() && resume != log.end() && cancelled < resume);

    // With suppression off, a later suppress request never touches stock.
    CHECK(!suppressStockAndWait(h.ctx));
    CHECK(countLog("suppress-start") == 1);
}

void testResumeReportsUnverifiedFailure() {
    Harness h;
    {
        std::lock_guard<std::mutex> l(fakes.mu);
        fakes.resumeReturns = false;
    }
    setSuppressionActive(h.ctx, false);
    CHECK(!resumeStockAndWait(h.ctx));
}

void testSuppressRequestsCoalesce() {
    Harness h;
    blockSuppress();
    requestStockSuppress(h.ctx);
    CHECK(waitForLog("suppress-start"));
    requestStockSuppress(h.ctx);
    requestStockSuppress(h.ctx);
    requestStockSuppress(h.ctx);
    releaseSuppress();
    CHECK(suppressStockAndWait(h.ctx));
    // One in flight plus at most one more for everything queued behind it (the waiter's own request
    // may coalesce into that second run or start a third).
    int runs = countLog("suppress-start");
    CHECK(runs >= 2 && runs <= 3);
}

void testRefreezeRepliesWithoutWaitingForVerification() {
    Harness h;
    {
        std::lock_guard<std::mutex> l(fakes.mu);
        fakes.tccDelayMs = 1'500;
        fakes.tccRunning = true;
    }
    int64_t start = nowMonotonicMs();
    CHECK(setStockFrozenForBroadcast(h.ctx, true));
    CHECK(nowMonotonicMs() - start < 500);
    // The slow check and the re-suppression happen on the worker instead.
    CHECK(waitForLog("tcc-check", 3'000));
    CHECK(waitForLog("suppress-start", 3'000));
    {
        std::lock_guard<std::mutex> l(fakes.mu);
        CHECK(fakes.tccThread == h.worker.get_id());
    }
}

void testRefreezeSkipsVerificationWhenSuppressionOff() {
    Harness h;
    setSuppressionActive(h.ctx, false);
    CHECK(setStockFrozenForBroadcast(h.ctx, true));
    sleepMs(100);
    CHECK(countLog("tcc-check") == 0);
}

// The other receivers of a screen broadcast may take seconds, and an unlock in between must not stop stock early.
void testAnOrderedBroadcastKeepsStockRunningUntilItsEnd() {
    Harness h;
    auto left = [&h]() {
        std::lock_guard<std::mutex> lock(h.ctx.mu);
        return h.ctx.broadcastThawed ? h.ctx.broadcastRefreezeAtMs - nowMonotonicMs() : -1;
    };
    CHECK(setStockFrozenForBroadcast(h.ctx, false, false));
    CHECK(left() > 0 && left() <= kPlainBroadcastMs);
    CHECK(setStockFrozenForBroadcast(h.ctx, false, true));
    CHECK(left() > 10'000);
    CHECK(setStockFrozenForBroadcast(h.ctx, false, false));
    CHECK(left() > 10'000);
    CHECK(setStockFrozenForBroadcast(h.ctx, true));
    CHECK(left() == -1);
}

// Android gives each app a minute for its start-up broadcast; stopped, stock would use up all of it.
void testABootBroadcastDoesNotWaitForStoppedStock() {
    const std::string pkg = "com.odin.dualscreen.assistant";
    CHECK(isBroadcastWith("    curApp=ProcessRecord{4c3b72e 4447:com.odin.dualscreen.assistant/1000}\n", pkg));
    CHECK(!isBroadcastWith("    curApp=ProcessRecord{4c3b72e 4447:com.odin.dualscreen.assistant.other/1000}\n", pkg));
    CHECK(!isBroadcastWith("    curApp=ProcessRecord{1 2:com.a/1000}\n  app=4447:com.odin.dualscreen.assistant/1000\n", pkg));
    CHECK(!isBroadcastWith("", pkg));

    Harness h;
    int64_t now = kBootBroadcastMs - 1'000;
    h.ctx.everRegistered = true;
    h.ctx.bootCheckAtMs = now;
    tickTimers(h.ctx, now);
    CHECK(waitForLog("broadcast-check"));
    sleepMs(50);
    CHECK(countLog("suppress-start") == 0);
    {
        std::lock_guard<std::mutex> l(fakes.mu);
        fakes.broadcastWaits = true;
    }
    tickTimers(h.ctx, now + 1);  // Not due yet.
    sleepMs(50);
    CHECK(countLog("broadcast-check") == 1);
    tickTimers(h.ctx, now + kBootCheckIntervalMs);
    CHECK(waitForLog("suppress-start"));
    // That was the last one: from here on the daemon doesn't wake up for it.
    CHECK(h.ctx.bootCheckAtMs == 0);
}

// Before setup is finished, and with the takeover off, AYN's panel is the player's only one: it must keep running.
void testRefreezeStopsStockOnlyWhileItIsTakenOver() {
    pid_t stock = fork();
    if (stock == 0) {
        while (true) pause();
    }
    CHECK(stock > 0);
    {
        Harness h;
        {
            std::lock_guard<std::mutex> lock(h.ctx.mu);
            h.ctx.stockPkg = readProcCmdline(stock);
            h.ctx.cachedStockPid = stock;
        }
        setSuppressionActive(h.ctx, false);
        CHECK(setStockFrozenForBroadcast(h.ctx, false));
        CHECK(setStockFrozenForBroadcast(h.ctx, true));
        sleepMs(50);
        CHECK(readProcState(stock) != 'T');

        setSuppressionActive(h.ctx, true);
        CHECK(setStockFrozenForBroadcast(h.ctx, true));
        sleepMs(50);
        CHECK(readProcState(stock) == 'T');
    }
    kill(stock, SIGKILL);
    waitpid(stock, nullptr, 0);
}

void testWorkerStopReleasesWaiters() {
    bool result = true;
    {
        Harness h;
        blockSuppress();
        requestStockSuppress(h.ctx);
        CHECK(waitForLog("suppress-start"));
        std::thread waiter([&h, &result]() { result = suppressStockAndWait(h.ctx); });
        sleepMs(20);
        {
            std::lock_guard<std::mutex> lock(h.ctx.mu);
            h.ctx.stockWorkerStop = true;
            h.ctx.stockEpoch.fetch_add(1);
            h.ctx.cv.notify_all();
        }
        waiter.join();
    }
    CHECK(!result);
}

void testRequestAfterWorkerExitDoesNotHang() {
    bool suppressed = true;
    bool resumed = true;
    {
        Harness h;
        {
            std::lock_guard<std::mutex> lock(h.ctx.mu);
            h.ctx.stockWorkerStop = true;
            h.ctx.cv.notify_all();
        }
        h.worker.join();
        h.worker = std::thread([]() {});  // The destructor joins it.
        suppressed = suppressStockAndWait(h.ctx);
        resumed = resumeStockAndWait(h.ctx);
    }
    CHECK(!suppressed);
    CHECK(!resumed);
}

void testRegisterAndUpdateWatchdogAcceptBothLegacyAndCompactPayloads() {
    DaemonContext ctx;
    ctx.wakeFd = eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
    int sp[2];
    CHECK(socketpair(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK | SOCK_CLOEXEC, 0, sp) == 0);

    auto readStatus = [](int fd) -> int32_t {
        uint8_t hdr[12]{};
        if (recv(fd, hdr, sizeof(hdr), 0) != sizeof(hdr)) return -999;
        uint32_t len = readU32(hdr + 8);
        if (len > 0) {
            std::vector<uint8_t> body(len);
            if (recv(fd, body.data(), len, 0) != static_cast<ssize_t>(len)) return -998;
        }
        return static_cast<int32_t>(readU32(hdr + 4));
    };

    // 1) Compact REGISTER_CLIENT (without trailing reserved byte) succeeds. The reply starts with the version, which is
    //    all an older app reads, and then names the install that started this daemon.
    char started[] = "--install=1766361600000";
    char* args[] = {started, started};
    parseArgs(2, args, ctx);
    handleRequest(ctx, sp[0], true, kOpRegisterClient, 1, registerPayload());
    uint8_t first[12 + 4 + 4 + 13]{};
    CHECK(recv(sp[1], first, sizeof(first), 0) == static_cast<ssize_t>(sizeof(first)));
    CHECK(static_cast<int32_t>(readU32(first + 4)) == kStatusOk);
    CHECK(static_cast<int32_t>(readU32(first + 12)) == kProtocolVersion);
    CHECK(std::string(reinterpret_cast<char*>(first + 20), 13) == "1766361600000");
    CHECK(ctx.controlFd == sp[0]);

    // 2) Legacy REGISTER_CLIENT (with trailing reserved byte) succeeds.
    auto legacyReg = registerPayload();
    appendU8(legacyReg, 0);
    handleRequest(ctx, sp[0], true, kOpRegisterClient, 2, legacyReg);
    CHECK(readStatus(sp[1]) == kStatusOk);

    // 3) REGISTER_CLIENT with extra garbage bytes fails with kStatusBadRequest.
    auto badReg = legacyReg;
    appendU8(badReg, 0);
    handleRequest(ctx, sp[0], true, kOpRegisterClient, 3, badReg);
    CHECK(readStatus(sp[1]) == kStatusBadRequest);

    // 4) Compact UPDATE_WATCHDOG_STATE succeeds.
    std::vector<uint8_t> compactUpdate;
    appendU8(compactUpdate, 0);
    handleRequest(ctx, sp[0], true, kOpUpdateWatchdogState, 4, compactUpdate);
    CHECK(readStatus(sp[1]) == kStatusOk);
    CHECK(!ctx.replaceStockPreferred);

    // 5) Legacy UPDATE_WATCHDOG_STATE (with trailing reserved byte) succeeds.
    std::vector<uint8_t> legacyUpdate;
    appendU8(legacyUpdate, 1);
    appendU8(legacyUpdate, 0);
    handleRequest(ctx, sp[0], true, kOpUpdateWatchdogState, 5, legacyUpdate);
    CHECK(readStatus(sp[1]) == kStatusOk);
    CHECK(ctx.replaceStockPreferred);

    // 6) UPDATE_WATCHDOG_STATE with extra garbage bytes fails with kStatusBadRequest.
    auto badUpdate = legacyUpdate;
    appendU8(badUpdate, 1);
    handleRequest(ctx, sp[0], true, kOpUpdateWatchdogState, 6, badUpdate);
    CHECK(readStatus(sp[1]) == kStatusBadRequest);

    close(sp[0]);
    close(sp[1]);
    close(ctx.wakeFd);
}

void testReadFileAllowsProcMeminfoAndRejectsDisallowedPaths() {
    DaemonContext ctx;
    ctx.wakeFd = eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
    int sp[2];
    CHECK(socketpair(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK | SOCK_CLOEXEC, 0, sp) == 0);

    auto readResp = [](int fd, std::string& outText) -> int32_t {
        outText.clear();
        uint8_t hdr[12]{};
        if (recv(fd, hdr, sizeof(hdr), 0) != sizeof(hdr)) return -999;
        uint32_t len = readU32(hdr + 8);
        if (len > 0) {
            std::vector<uint8_t> body(len);
            size_t got = 0;
            while (got < len) {
                ssize_t n = recv(fd, body.data() + got, len - got, 0);
                if (n <= 0) return -998;
                got += static_cast<size_t>(n);
            }
            PayloadReader r{body.data(), body.size()};
            r.readString(outText);
        }
        return static_cast<int32_t>(readU32(hdr + 4));
    };

    std::string text;
    std::vector<uint8_t> meminfoReq;
    appendString(meminfoReq, "/proc/meminfo");
    handleRequest(ctx, sp[0], true, kOpReadFile, 1, meminfoReq);
    CHECK(readResp(sp[1], text) == kStatusOk);
    CHECK(text.find("MemTotal:") != std::string::npos);

    std::vector<uint8_t> versionReq;
    appendString(versionReq, "/proc/version");
    handleRequest(ctx, sp[0], true, kOpReadFile, 2, versionReq);
    CHECK(readResp(sp[1], text) == kStatusForbidden);

    std::vector<uint8_t> passwdReq;
    appendString(passwdReq, "/etc/passwd");
    handleRequest(ctx, sp[0], true, kOpReadFile, 3, passwdReq);
    CHECK(readResp(sp[1], text) == kStatusForbidden);

    close(sp[0]);
    close(sp[1]);
    close(ctx.wakeFd);
}

bool allowAnyPathForTest(const std::string&) { return true; }

void testCachedFdReaderPreadAndLruEviction() {
    char dirTmpl[] = "/tmp/voima_fd_cache_XXXXXX";
    char* dirPath = mkdtemp(dirTmpl);
    CHECK(dirPath != nullptr);
    if (!dirPath) return;

    CachedFdReader reader;
    std::string p0 = std::string(dirPath) + "/f0";
    {
        int fd = open(p0.c_str(), O_WRONLY | O_CREAT | O_TRUNC, 0600);
        CHECK(fd >= 0);
        CHECK(write(fd, "111\n", 4) == 4);
        close(fd);
    }

    std::string out;
    CHECK(reader.readWithValidator(p0, out, kMaxReadFileBytes, allowAnyPathForTest, true) == ReadFileResult::Ok);
    CHECK(trimString(out) == "111");
    CHECK(reader.size() == 1);

    // Overwrite in place and re-read via cached pread(0).
    {
        int fd = open(p0.c_str(), O_WRONLY | O_TRUNC);
        CHECK(fd >= 0);
        CHECK(write(fd, "22222\n", 6) == 6);
        close(fd);
    }
    CHECK(reader.readWithValidator(p0, out, kMaxReadFileBytes, allowAnyPathForTest, true) == ReadFileResult::Ok);
    CHECK(trimString(out) == "22222");
    CHECK(reader.size() == 1);

    // Insert > kMaxCachedFds files and verify LRU cap at kMaxCachedFds (64).
    std::vector<std::string> created{p0};
    for (size_t i = 1; i <= kMaxCachedFds + 6; ++i) {
        std::string p = std::string(dirPath) + "/f" + std::to_string(i);
        int fd = open(p.c_str(), O_WRONLY | O_CREAT | O_TRUNC, 0600);
        CHECK(fd >= 0);
        std::string val = std::to_string(i) + "\n";
        CHECK(write(fd, val.data(), val.size()) == static_cast<ssize_t>(val.size()));
        close(fd);
        created.push_back(p);
        CHECK(reader.readWithValidator(p, out, kMaxReadFileBytes, allowAnyPathForTest, true) == ReadFileResult::Ok);
        CHECK(trimString(out) == std::to_string(i));
    }
    CHECK(reader.size() == kMaxCachedFds);

    // Real /proc/stat via strict allowlist is truncated before intr/softirq and cached.
    CachedFdReader strict;
    CHECK(strict.readAllowed("/proc/stat", out, kMaxReadFileBytes) == ReadFileResult::Ok);
    CHECK(out.find("cpu0") != std::string::npos);
    CHECK(out.find("intr") == std::string::npos);
    CHECK(out.find("softirq") == std::string::npos);
    CHECK(strict.size() == 1);
    std::string out2;
    CHECK(strict.readAllowed("/proc/stat", out2, kMaxReadFileBytes) == ReadFileResult::Ok);
    CHECK(out2.find("cpu0") != std::string::npos);
    CHECK(strict.size() == 1);
    CHECK(strict.readAllowed("/sys/../etc/passwd", out, kMaxReadFileBytes) == ReadFileResult::Forbidden);
    CHECK(strict.readAllowed("/etc/passwd", out, kMaxReadFileBytes) == ReadFileResult::Forbidden);

    reader.clear();
    for (const auto& p : created) unlink(p.c_str());
    rmdir(dirPath);
}

void testProcStatTruncationAndParsingHelpers() {
    // Chunked truncation: split mid-token across chunks.
    {
        std::string buf;
        size_t scanPos = 0;
        bool sawCpu = false;
        buf += "cpu  10 20 30 40 5 6 7 8\ncp";
        CHECK(!truncateAfterProcStatCpuLines(buf, scanPos, sawCpu));
        buf += "u0 1 2 3 4 5 6 7 8\nin";
        CHECK(!truncateAfterProcStatCpuLines(buf, scanPos, sawCpu));
        buf += "tr 999 0 0 0\nsoftirq 1 2 3\n";
        CHECK(truncateAfterProcStatCpuLines(buf, scanPos, sawCpu));
        CHECK(buf == "cpu  10 20 30 40 5 6 7 8\ncpu0 1 2 3 4 5 6 7 8\n");
    }

    // parseLeadingInt
    int32_t v = -1;
    CHECK(parseLeadingInt("43 %", v) && v == 43);
    CHECK(parseLeadingInt("  100%", v) && v == 100);
    CHECK(!parseLeadingInt("no-digits", v));
    CHECK(!parseLeadingInt("-15 %", v));
    CHECK(parseLeadingInt("999999999999999", v) && v >= 100);

    // parseThermalMilliC (exact ThermalZones.parseTempC rules)
    int32_t mc = 0;
    CHECK(parseThermalMilliC(35200, mc) && mc == 35200);
    CHECK(parseThermalMilliC(352, mc) && mc == 35200);
    CHECK(parseThermalMilliC(35, mc) && mc == 35000);
    CHECK(parseThermalMilliC(-20000, mc) && mc == -20000);
    CHECK(!parseThermalMilliC(-20001, mc));
    CHECK(parseThermalMilliC(150000, mc) && mc == 150000);
    CHECK(!parseThermalMilliC(150001, mc));
    CHECK(!parseThermalMilliC(-25, mc));
    CHECK(!parseThermalMilliC(INT32_MIN, mc));

    // parseProcStatCores
    std::string sampleStat =
        "cpu  100 20 30 400 50 6 7 8 0 0\n"
        "cpu0 10 2 3 40 5 6 7 8 0 0\n"
        "cpu7 1000 0 200 3000 100 0 0 50\n"
        "intr 12345 0 0\n"
        "cpu9 1 1 1 1\n";
    auto cores = parseProcStatCores(sampleStat);
    CHECK(cores.size() == 2);
    CHECK(cores[0].cpuId == 0 && cores[0].busy == (10 + 2 + 3 + 6 + 7 + 8) && cores[0].total == (36 + 40 + 5));
    CHECK(cores[1].cpuId == 7 && cores[1].busy == (1000 + 0 + 200 + 0 + 0 + 50) && cores[1].total == (1250 + 3000 + 100));
}

void testReadFilesBatchSocketRoundTrip() {
    DaemonContext ctx;
    ctx.wakeFd = eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
    int sp[2];
    CHECK(socketpair(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK | SOCK_CLOEXEC, 0, sp) == 0);

    auto readFrame = [](int fd, int32_t& statusOut, std::vector<uint8_t>& bodyOut) -> bool {
        uint8_t hdr[12]{};
        if (recv(fd, hdr, sizeof(hdr), 0) != sizeof(hdr)) return false;
        statusOut = static_cast<int32_t>(readU32(hdr + 4));
        uint32_t len = readU32(hdr + 8);
        bodyOut.resize(len);
        size_t got = 0;
        while (got < len) {
            ssize_t n = recv(fd, bodyOut.data() + got, len - got, 0);
            if (n <= 0) return false;
            got += static_cast<size_t>(n);
        }
        return true;
    };

    std::vector<uint8_t> req;
    appendI32(req, 4);
    appendString(req, "/proc/meminfo");
    appendString(req, "/etc/passwd");
    appendString(req, "/proc/stat");
    appendString(req, "/sys/nonexistent_voima_test_path");

    handleRequest(ctx, sp[0], true, kOpReadFilesBatch, 1, req);
    int32_t status = -999;
    std::vector<uint8_t> body;
    CHECK(readFrame(sp[1], status, body));
    CHECK(status == kStatusOk);

    PayloadReader r{body.data(), body.size()};
    bool ok0 = false, ok1 = false, ok2 = false, ok3 = false;
    std::string s0, s1, s2, s3;
    CHECK(r.readBool(ok0) && r.readString(s0));
    CHECK(r.readBool(ok1) && r.readString(s1));
    CHECK(r.readBool(ok2) && r.readString(s2));
    CHECK(r.readBool(ok3) && r.readString(s3));
    CHECK(r.pos == r.size);

    CHECK(ok0 && s0.find("MemTotal:") != std::string::npos);
    CHECK(!ok1 && s1.empty());
    CHECK(ok2 && s2.find("cpu0") != std::string::npos && s2.find("intr") == std::string::npos);
    CHECK(!ok3 && s3.empty());

    // Over-cap count returns kStatusBadRequest.
    std::vector<uint8_t> badReq;
    appendI32(badReq, kMaxBatchReadCount + 1);
    handleRequest(ctx, sp[0], true, kOpReadFilesBatch, 2, badReq);
    CHECK(readFrame(sp[1], status, body));
    CHECK(status == kStatusBadRequest);

    close(sp[0]);
    close(sp[1]);
    close(ctx.wakeFd);
}

std::unordered_map<std::string, std::string> gFakeFiles;

ReadFileResult fakeReadFileOp(DaemonContext&, const std::string& path, std::string& out, size_t) {
    auto it = gFakeFiles.find(path);
    if (it == gFakeFiles.end()) return ReadFileResult::IoError;
    out = it->second;
    return ReadFileResult::Ok;
}

void testSamplePowerSocketRoundTrip() {
    auto readFrame = [](int fd, int32_t& statusOut, std::vector<uint8_t>& bodyOut) -> bool {
        uint8_t hdr[12]{};
        if (recv(fd, hdr, sizeof(hdr), 0) != sizeof(hdr)) return false;
        statusOut = static_cast<int32_t>(readU32(hdr + 4));
        uint32_t len = readU32(hdr + 8);
        bodyOut.resize(len);
        size_t got = 0;
        while (got < len) {
            ssize_t n = recv(fd, bodyOut.data() + got, len - got, 0);
            if (n <= 0) return false;
            got += static_cast<size_t>(n);
        }
        return true;
    };

    // 1) Full fake-backed round-trip verifying every field and parsing rule.
    {
        gFakeFiles.clear();
        gFakeFiles["/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage"] = " 43 %\n";
        gFakeFiles["/sys/class/thermal/thermal_zone0/temp"] = "51000\n";
        gFakeFiles["/sys/class/thermal/thermal_zone1/temp"] = "55300\n";
        gFakeFiles["/sys/class/thermal/thermal_zone2/temp"] = "49000\n";
        gFakeFiles["/sys/class/thermal/thermal_zone3/temp"] = "352\n";
        gFakeFiles["/sys/class/thermal/thermal_zone4/temp"] = "38750\n";
        gFakeFiles["/sys/class/thermal/thermal_zone5/temp"] = "999999\n";
        gFakeFiles["/sys/class/gpio5_pwm2/duty"] = "25000\n";
        gFakeFiles["/proc/stat"] =
            "cpu  100 0 200 300 10 0 0 0\n"
            "cpu0 10 2 3 40 5 6 7 8\n"
            "cpu7 100 0 200 300 50 0 0 10\n"
            "intr 99999 0 0\n";

        DaemonContext ctx;
        ctx.readFileOp = fakeReadFileOp;
        ctx.wakeFd = eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
        int sp[2];
        CHECK(socketpair(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK | SOCK_CLOEXEC, 0, sp) == 0);

        std::vector<uint8_t> req;
        appendString(req, "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage");
        appendI32(req, 2);
        appendString(req, "/sys/class/thermal/thermal_zone0/temp");
        appendString(req, "/sys/class/thermal/thermal_zone1/temp");
        appendI32(req, 1);
        appendString(req, "/sys/class/thermal/thermal_zone2/temp");
        appendI32(req, 1);
        appendString(req, "/sys/class/thermal/thermal_zone3/temp");
        appendI32(req, 2);
        appendString(req, "/sys/class/thermal/thermal_zone4/temp");
        appendString(req, "/sys/class/thermal/thermal_zone5/temp");
        appendString(req, "/sys/class/gpio5_pwm2/duty");
        appendU8(req, 1);

        handleRequest(ctx, sp[0], true, kOpSamplePower, 10, req);
        int32_t status = -999;
        std::vector<uint8_t> body;
        CHECK(readFrame(sp[1], status, body));
        CHECK(status == kStatusOk);

        PayloadReader r{body.data(), body.size()};
        int32_t gpuBusy = 0, cpuC = 0, gpuC = 0, battMilliC = 0, skinMilliC = 0, fanDuty = 0, coreCount = 0;
        CHECK(r.readI32(gpuBusy));
        CHECK(r.readI32(cpuC));
        CHECK(r.readI32(gpuC));
        CHECK(r.readI32(battMilliC));
        CHECK(r.readI32(skinMilliC));
        CHECK(r.readI32(fanDuty));
        CHECK(r.readI32(coreCount));
        CHECK(gpuBusy == 43);
        CHECK(cpuC == 55);
        CHECK(gpuC == 49);
        CHECK(battMilliC == 35200);
        CHECK(skinMilliC == 38750);
        CHECK(fanDuty == 25000);
        CHECK(coreCount == 2);

        int32_t id0 = -1, id1 = -1;
        int64_t b0 = 0, t0 = 0, b1 = 0, t1 = 0;
        CHECK(r.readI32(id0) && r.readI64(b0) && r.readI64(t0));
        CHECK(r.readI32(id1) && r.readI64(b1) && r.readI64(t1));
        CHECK(r.pos == r.size);
        CHECK(id0 == 0 && b0 == 36 && t0 == 81);
        CHECK(id1 == 7 && b1 == 310 && t1 == 660);

        // A broken sensor or another unit among the zones: Auto and the fan follow these, so only real temperatures count.
        gFakeFiles["/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage"] = "-15 %\n";
        gFakeFiles["/sys/class/thermal/thermal_zone0/temp"] = "9999999\n";
        gFakeFiles["/sys/class/thermal/thermal_zone1/temp"] = "72\n";
        gFakeFiles["/sys/class/thermal/thermal_zone2/temp"] = "-273000\n";
        handleRequest(ctx, sp[0], true, kOpSamplePower, 12, req);
        CHECK(readFrame(sp[1], status, body));
        CHECK(status == kStatusOk);
        PayloadReader br{body.data(), body.size()};
        CHECK(br.readI32(gpuBusy) && gpuBusy == -1);
        CHECK(br.readI32(cpuC) && cpuC == 72);
        CHECK(br.readI32(gpuC) && gpuC == INT32_MIN);

        // 72 degrees against 55000 millidegrees.
        gFakeFiles["/sys/class/thermal/thermal_zone0/temp"] = "55000\n";
        handleRequest(ctx, sp[0], true, kOpSamplePower, 13, req);
        CHECK(readFrame(sp[1], status, body));
        PayloadReader mr{body.data(), body.size()};
        CHECK(mr.readI32(gpuBusy) && mr.readI32(cpuC) && cpuC == 72);

        // Absent fields + readProcStat=false.
        std::vector<uint8_t> emptyReq;
        appendString(emptyReq, "");
        appendI32(emptyReq, 0);
        appendI32(emptyReq, 0);
        appendI32(emptyReq, 0);
        appendI32(emptyReq, 0);
        appendString(emptyReq, "");
        appendU8(emptyReq, 0);
        handleRequest(ctx, sp[0], true, kOpSamplePower, 11, emptyReq);
        CHECK(readFrame(sp[1], status, body));
        CHECK(status == kStatusOk);
        PayloadReader er{body.data(), body.size()};
        CHECK(er.readI32(gpuBusy) && gpuBusy == -1);
        CHECK(er.readI32(cpuC) && cpuC == INT32_MIN);
        CHECK(er.readI32(gpuC) && gpuC == INT32_MIN);
        CHECK(er.readI32(battMilliC) && battMilliC == INT32_MIN);
        CHECK(er.readI32(skinMilliC) && skinMilliC == INT32_MIN);
        CHECK(er.readI32(fanDuty) && fanDuty == -1);
        CHECK(er.readI32(coreCount) && coreCount == 0);
        CHECK(er.pos == er.size);

        close(sp[0]);
        close(sp[1]);
        close(ctx.wakeFd);
    }

    // 2) Real host /proc/stat via default readAllowedCachedFile.
    {
        DaemonContext ctx;
        ctx.wakeFd = eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
        int sp[2];
        CHECK(socketpair(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK | SOCK_CLOEXEC, 0, sp) == 0);

        std::vector<uint8_t> req;
        appendString(req, "");
        appendI32(req, 0);
        appendI32(req, 0);
        appendI32(req, 0);
        appendI32(req, 0);
        appendString(req, "");
        appendU8(req, 1);
        handleRequest(ctx, sp[0], true, kOpSamplePower, 12, req);
        int32_t status = -999;
        std::vector<uint8_t> body;
        CHECK(readFrame(sp[1], status, body));
        CHECK(status == kStatusOk);
        PayloadReader r{body.data(), body.size()};
        int32_t skip = 0, coreCount = 0;
        for (int i = 0; i < 6; ++i) CHECK(r.readI32(skip));
        CHECK(r.readI32(coreCount));
        CHECK(coreCount >= 1);
        for (int i = 0; i < coreCount; ++i) {
            int32_t id = -1;
            int64_t busy = -1, total = -1;
            CHECK(r.readI32(id) && r.readI64(busy) && r.readI64(total));
            CHECK(id >= 0 && busy >= 0 && total >= busy);
        }
        CHECK(r.pos == r.size);

        close(sp[0]);
        close(sp[1]);
        close(ctx.wakeFd);
    }
}

// A stock check that falls due while stock is thawed looks once, and the loop sleeps on.
void testDueStockCheckDoesNotSpinWhileThawed() {
    DaemonContext ctx;
    int64_t now = nowMonotonicMs();
    ctx.everRegistered = true;
    ctx.controlFd = 1000;
    ctx.interactive = true;
    ctx.suppressionActive = true;
    ctx.nextStockCheckAtMs = now - 10;
    CHECK(computePollTimeoutMs(ctx, now) == 0);

    ctx.broadcastThawed = true;
    ctx.broadcastRefreezeAtMs = now + 300;
    CHECK(computePollTimeoutMs(ctx, now) == 0);
    tickTimers(ctx, now);
    CHECK(computePollTimeoutMs(ctx, now) == 300);
    ctx.controlFd = -1;
}

// ---- Keyboard and touchpad ----

std::vector<struct input_event> drainEvents(int fd) {
    std::vector<struct input_event> out;
    struct input_event e {};
    while (read(fd, &e, sizeof(e)) == static_cast<ssize_t>(sizeof(e))) {
        if (e.type != EV_SYN) out.push_back(e);
    }
    return out;
}

void sendRecord(int fd, uint8_t type, int16_t a, int16_t b) {
    uint8_t r[kRecordSize] = {type, static_cast<uint8_t>(a & 0xFF), static_cast<uint8_t>((a >> 8) & 0xFF),
                              static_cast<uint8_t>(b & 0xFF), static_cast<uint8_t>((b >> 8) & 0xFF)};
    CHECK(write(fd, r, sizeof(r)) == static_cast<ssize_t>(sizeof(r)));
}

struct FakeDevices {
    int keys[2];
    int mouse[2];
    int touch[2];
    int link[2];
    VirtualInput input;
    FakeDevices() {
        CHECK(pipe2(keys, O_NONBLOCK) == 0);
        CHECK(pipe2(mouse, O_NONBLOCK) == 0);
        CHECK(pipe2(touch, O_NONBLOCK) == 0);
        CHECK(socketpair(AF_UNIX, SOCK_STREAM, 0, link) == 0);
        input.keyboard = keys[1];
        input.mouse = mouse[1];
        input.touch = touch[1];
    }
    ~FakeDevices() {
        for (int fd : {keys[0], keys[1], mouse[0], mouse[1], touch[0], input.touch, link[0]}) close(fd);
    }
};

void testLostKeyboardConnectionReleasesEverything() {
    FakeDevices d;
    sendRecord(d.link[1], kRecordKey, KEY_W, 1);
    sendRecord(d.link[1], kRecordKey, KEY_LEFTSHIFT, 1);
    sendRecord(d.link[1], kRecordButton, 1, 1);
    // A record cut off by the crash changes nothing.
    uint8_t half[2] = {kRecordKey, KEY_A};
    CHECK(write(d.link[1], half, sizeof(half)) == 2);
    close(d.link[1]);
    CHECK(!pumpRecords(d.link[0], d.input));
    CHECK(d.input.downCount() == 0);
    auto keys = drainEvents(d.keys[0]);
    CHECK(keys.size() == 4);
    CHECK(keys[0].code == KEY_W && keys[0].value == 1);
    CHECK(keys[2].value == 0 && keys[3].value == 0);
    auto mouse = drainEvents(d.mouse[0]);
    CHECK(mouse.size() == 2 && mouse[1].code == BTN_RIGHT && mouse[1].value == 0);
}

void testKeyboardRecords() {
    FakeDevices d;
    sendRecord(d.link[1], kRecordKey, KEY_A, 1);
    sendRecord(d.link[1], kRecordKey, KEY_A, 1);  // Already down.
    sendRecord(d.link[1], kRecordKey, KEY_A, 0);
    sendRecord(d.link[1], kRecordKey, KEY_A, 0);  // Already up.
    sendRecord(d.link[1], kRecordKey, KEY_POWER, 1);
    sendRecord(d.link[1], kRecordKey, KEY_Q, 1);
    sendRecord(d.link[1], kRecordKey, -5, 1);
    sendRecord(d.link[1], kRecordButton, 9, 1);
    sendRecord(d.link[1], kRecordMove, -300, 7);
    sendRecord(d.link[1], kRecordWheel, 0, -2);
    sendRecord(d.link[1], kRecordClosed, 0, 0);
    close(d.link[1]);
    CHECK(pumpRecords(d.link[0], d.input));
    CHECK(drainEvents(d.keys[0]).size() == 2);
    auto mouse = drainEvents(d.mouse[0]);
    CHECK(mouse.size() == 3);
    CHECK(mouse[0].code == REL_X && mouse[0].value == -300);
    CHECK(mouse[1].code == REL_Y && mouse[1].value == 7);
    CHECK(mouse[2].code == REL_WHEEL && mouse[2].value == -2);
}

void testTouchModeFinger() {
    FakeDevices d;
    sendRecord(d.link[1], kRecordTouchUp, 0, 0);  // Nothing is down yet.
    sendRecord(d.link[1], kRecordTouch, 100, 32767);
    sendRecord(d.link[1], kRecordTouch, 200, 300);
    sendRecord(d.link[1], kRecordTouch, -1, 300);  // Off the screen.
    sendRecord(d.link[1], kRecordTouchUp, 0, 0);
    sendRecord(d.link[1], kRecordClosed, 0, 0);
    close(d.link[1]);
    CHECK(pumpRecords(d.link[0], d.input));
    auto e = drainEvents(d.touch[0]);
    CHECK(e.size() == 8);
    if (e.size() != 8) return;
    CHECK(e[0].code == ABS_MT_TRACKING_ID && e[0].value == 1);
    CHECK(e[1].code == ABS_MT_POSITION_X && e[1].value == 100);
    CHECK(e[2].code == ABS_MT_POSITION_Y && e[2].value == 32767);
    CHECK(e[3].code == BTN_TOUCH && e[3].value == 1);
    CHECK(e[4].value == 200 && e[5].value == 300);
    CHECK(e[6].code == ABS_MT_TRACKING_ID && e[6].value == -1);
    CHECK(e[7].code == BTN_TOUCH && e[7].value == 0);
    CHECK(drainEvents(d.mouse[0]).empty());
}

void testNoFingerStaysDown() {
    for (int how = 0; how < 3; how++) {
        FakeDevices d;
        sendRecord(d.link[1], kRecordTouch, 100, 200);
        if (how == 1) sendRecord(d.link[1], kRecordReleaseAll, 0, 0);
        if (how == 2) sendRecord(d.link[1], kRecordTouchScreen, 0, 0);
        close(d.link[1]);  // The app is gone, in the first case without a word.
        CHECK(!pumpRecords(d.link[0], d.input));
        CHECK(d.input.downCount() == 0);
        CHECK((d.input.touch < 0) == (how == 2));
        auto e = drainEvents(d.touch[0]);
        CHECK(e.size() == 6);
        if (e.size() != 6) continue;
        CHECK(e[4].code == ABS_MT_TRACKING_ID && e[4].value == -1);
        CHECK(e[5].code == BTN_TOUCH && e[5].value == 0);
    }
}

void testOnlyTheRealTopTouchscreenGivesItsName() {
    auto id = [](uint16_t bus, uint16_t vendor) {
        input_id i{};
        i.bustype = bus;
        i.vendor = vendor;
        return i;
    };
    CHECK(isTopTouchscreen(id(BUS_I2C, 0), 1080, 1920));
    CHECK(isTopTouchscreen(id(BUS_SPI, 0), 1079, 1919));
    CHECK(!isTopTouchscreen(id(BUS_I2C, 0), 1080, 1240));  // The bottom one.
    CHECK(!isTopTouchscreen(id(BUS_VIRTUAL, kVendor), kTouchMax, kTouchMax));
    CHECK(!isTopTouchscreen(id(BUS_VIRTUAL, 0), 1080, 1920));  // Another app's.
    CHECK(!isTopTouchscreen(id(BUS_USB, 0x222a), 1920, 1080));
    CHECK(!isTopTouchscreen(id(BUS_BLUETOOTH, 0x222a), 1920, 1080));
    // This computer has no such touchscreen.
    CHECK(topTouchscreenName() == "fts_ts");
}

void testKeyboardKeysAndMap() {
    // Linux's Q makes Android restart apps; its stand-in types Q instead.
    CHECK(!isKeyboardKey(KEY_Q));
    CHECK(isKeyboardKey(kStandInForQ));
    for (int k : {KEY_W, KEY_ESC, KEY_SPACE, KEY_LEFTALT, KEY_F1, KEY_F10, KEY_F11, KEY_F12, KEY_UP, KEY_DELETE, KEY_BACK, KEY_HOMEPAGE, KEY_APPSELECT,
                  KEY_KPENTER, KEY_KPEQUAL, KEY_KPCOMMA, KEY_KPLEFTPAREN, KEY_KPRIGHTPAREN}) CHECK(isKeyboardKey(k));
    for (int k : {0, KEY_POWER, KEY_SLEEP, KEY_SYSRQ, KEY_VOLUMEUP, KEY_WAKEUP}) CHECK(!isKeyboardKey(k));
    CHECK(withStandInForQ("type FULL\n\nkey A {\n}\n") == "type FULL\n\nmap key 183 Q\n\nkey A {\n}\n");
    CHECK(withStandInForQ("nothing here").empty());

    // The borrowed keypad keys become Cyrillic, with Alt for the rest of the alphabet (leaving NUMPAD_ENTER untouched).
    CHECK(kCyrillicKeys == 19);
    CHECK(kCyrillicAlts == 14);
    std::string map = "type FULL\n\nmap key 183 Q\nkey NUMPAD_ENTER {\n    base: '\\n'\n}\n";
    for (size_t i = 0; i < kCyrillicKeys; i++) {
        map += std::string("key ") + kCyrillicKeyNames[i] + " {\n    base: fallback INSERT\n}\n";
    }
    std::string cyrillic = withCyrillicLetters(map);
    CHECK(!cyrillic.empty());
    CHECK(cyrillic.find("label:                              '\\u043e'") != std::string::npos);
    CHECK(cyrillic.find("base:                               '\\u043e'") != std::string::npos);
    CHECK(cyrillic.find("shift, capslock:                    '\\u041e'") != std::string::npos);
    CHECK(cyrillic.find("alt:                                '\\u0431'") != std::string::npos);
    CHECK(cyrillic.find("alt+shift:                          '\\u0411'") != std::string::npos);
    CHECK(cyrillic.find("alt+shift:                          '\\u0401'") != std::string::npos);  // ё -> Ё
    CHECK(cyrillic.find("alt:                                '\\u044f'") != std::string::npos);  // я
    CHECK(cyrillic.find("alt+shift:                          '\\u042f'") != std::string::npos);  // Я
    CHECK(cyrillic.find("key NUMPAD_ENTER {\n    base: '\\n'\n}") != std::string::npos);
    CHECK(cyrillic.find("fallback INSERT") == std::string::npos);
    CHECK(withCyrillicLetters("type FULL\n\nkey A {\n}\n").empty());
    // This computer has no Android key map to start from.
    int before = logLines;
    CHECK(!writeKeyMap());
    CHECK(logLines == before + 1);
}

void testInputMethodRestoreDecision() {
    const std::string ours = "fi.voima.thor/.panel.keyboard.KeyboardIme";
    CHECK(needsInputMethodRestore(ours, ours));
    CHECK(needsInputMethodRestore("", ours));
    CHECK(needsInputMethodRestore("null", ours));
    CHECK(!needsInputMethodRestore("com.example.keys/.Ime", ours));  // Theirs already, or picked meanwhile.
    CHECK(isValidInputMethodId(ours));
    CHECK(isValidInputMethodId("com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME"));
    for (const char* bad : {"", "nopackage", "a.b/", "--user/0", "a.b/c;reboot", "a.b/c d"}) CHECK(!isValidInputMethodId(bad));
}

// ---- The gamepad reader's mask ----

struct MaskCall {
    int calls = 0;
    int fd = -1;
    unsigned long request = 0;
    unsigned char arg[16] = {};
    uint64_t codes[EV_CNT] = {};
    int fails = 0;
    int failsFor = -1;  // Only for this type of event, or for all.
} maskCall;

void testKeyMaskLetsOnlyKeysAndTheDpadThrough() {
    maskCall = {};
    CHECK(passButtonsOnly(7) == 0);
    CHECK(maskCall.calls == 2);
    CHECK(maskCall.fd == 7);
    CHECK(maskCall.request == 0x40104593);
    // Little-endian: type EV_SYN, 8 bytes of codes, then their address.
    const unsigned char start[8] = {0, 0, 0, 0, 8, 0, 0, 0};
    CHECK(memcmp(maskCall.arg, start, sizeof(start)) == 0);
    for (int type = 0; type < EV_CNT; ++type) CHECK(((maskCall.codes[EV_SYN] >> type) & 1) == (type == EV_KEY || type == EV_ABS ? 1u : 0u));
    for (int axis = 0; axis < ABS_CNT; ++axis) CHECK(((maskCall.codes[EV_ABS] >> axis) & 1) == (axis == ABS_HAT0X || axis == ABS_HAT0Y ? 1u : 0u));

    // Without the d-pad's own mask the sticks stay out all the same.
    maskCall = {};
    maskCall.failsFor = EV_ABS;
    maskCall.fails = EINVAL;
    CHECK(passButtonsOnly(7) == 0);
    CHECK(maskCall.codes[EV_SYN] == uint64_t{1} << EV_KEY);
}

void testKeyMaskReportsWhyItFailed() {
    for (int error : {EINVAL, ENODEV, EACCES}) {
        maskCall = {};
        maskCall.fails = error;
        CHECK(passButtonsOnly(7) == error);
    }
    // The real ioctl on what is no event node.
    input_mask mask{};
    int fd = open("/dev/null", O_RDONLY);
    CHECK(ioctl(fd, EVIOCSMASK, &mask) == -1 && errno == ENOTTY);
    close(fd);
}

/** What the kernel says of a touchscreen. */
struct TouchCall {
    bool on = false;
    int maxX = 0, maxY = 0, maxSlot = 0;
    int32_t ids[32] = {}, xs[32] = {}, ys[32] = {};
} touchCall;

int fakeTouch(unsigned long request, void* arg) {
    auto range = [&](int maximum) {
        input_absinfo info{};
        info.maximum = maximum;
        memcpy(arg, &info, sizeof(info));
        return 0;
    };
    if (request == EVIOCGABS(ABS_MT_POSITION_X)) return range(touchCall.maxX);
    if (request == EVIOCGABS(ABS_MT_POSITION_Y)) return range(touchCall.maxY);
    if (request == EVIOCGABS(ABS_MT_SLOT)) return range(touchCall.maxSlot);
    if (_IOC_NR(request) != 0x0a) { errno = EINVAL; return -1; }
    auto* values = static_cast<int32_t*>(arg);
    const int32_t* from = values[0] == ABS_MT_TRACKING_ID ? touchCall.ids : values[0] == ABS_MT_POSITION_X ? touchCall.xs : touchCall.ys;
    memcpy(values + 1, from, (touchCall.maxSlot + 1) * sizeof(int32_t));
    return 0;
}

void testTheFingerOnTheTopScreen() {
    touchCall = {};
    touchCall.on = true;
    touchCall.maxX = 1080;
    touchCall.maxY = 1920;
    touchCall.maxSlot = 21;
    for (int32_t& id : touchCall.ids) id = -1;
    CHECK(fingerOf(7) == kNoFinger);
    touchCall.ids[3] = 41;
    touchCall.xs[3] = 1070;
    touchCall.ys[3] = 905;
    CHECK(fingerOf(7) == ((int64_t{1070} << 32) | 905));
    // The bottom screen's own.
    touchCall.maxY = 1240;
    CHECK(fingerOf(7) == kNotTheTopScreen);
    touchCall = {};
    // The real ioctl on what is no event node.
    int fd = open("/dev/null", O_RDONLY);
    input_absinfo info{};
    CHECK(ioctl(fd, EVIOCGABS(ABS_MT_SLOT), &info) == -1);
    close(fd);
}

void testParseRecentsFocusLock() {
    std::string mode, key;
    CHECK(parseRecentsFocusLock("2,1", mode, key) && mode == "2" && key == "1");
    CHECK(parseRecentsFocusLock("0,0", mode, key) && mode == "0" && key == "0");
    CHECK(!parseRecentsFocusLock("0", mode, key));
    CHECK(!parseRecentsFocusLock("", mode, key));
    CHECK(!parseRecentsFocusLock("3,1", mode, key));
    CHECK(!parseRecentsFocusLock("2,2", mode, key));
}

void testOnlyAPowerLevelGetsNearACommand() {
    CHECK(isChargingPowerLevel("0"));
    CHECK(isChargingPowerLevel("1"));
    CHECK(isChargingPowerLevel("18"));
    for (const char* bad : {"", " 1", "1 ", "-1", "100", "1;", "1\n", "a", "$("}) CHECK(!isChargingPowerLevel(bad));
}

// While >= 0, commands are only written here, and the charge limit holds with the power level 18 and AYN's 80 % box to give back.
int commandsFd = -1;
const char* listedPackages = "";

std::string commandsWhileTheLimitHolds(const char* packages, void (*run)(DaemonContext&)) {
    int fds[2] = {-1, -1};
    CHECK(pipe2(fds, O_CLOEXEC | O_NONBLOCK) == 0);
    DaemonContext ctx;
    ctx.stockPkg = "com.example.nonexistent.stock";
    listedPackages = packages;
    commandsFd = fds[1];
    run(ctx);
    commandsFd = -1;
    std::string commands;
    char buf[4096];
    for (ssize_t n; (n = read(fds[0], buf, sizeof(buf))) > 0;) commands.append(buf, static_cast<size_t>(n));
    close(fds[0]);
    close(fds[1]);
    return commands;
}

bool contains(const std::string& text, const char* part) { return text.find(part) != std::string::npos; }

void testOnlyAnUninstallGivesBackWhatTheChargeLimitSet() {
    const char* installed = "package:fi.voima.thor\npackage:fi.voima.thor.other\n";
    const char* gone = "package:fi.voima.thor.other\n";
    // The app's process ended: a restart, a crash or an update.
    const auto appEnds = [](DaemonContext& ctx) {
        ctx.everRegistered = true;
        ctx.disconnectedAtMs = 1;
        tickTimers(ctx, ctx.disconnectedAtMs + kRestartGraceMs);
        CHECK(ctx.restoreRequested != contains(listedPackages, "package:fi.voima.thor\n"));
    };
    // An update replaces the daemon too, and the old one gives AYN's panel back first.
    const auto daemonEnds = [](DaemonContext& ctx) { performStockRestore(ctx, "test"); };

    const std::string restarted = commandsWhileTheLimitHolds(installed, appEnds);
    CHECK(contains(restarted, "am start-foreground-service"));
    CHECK(!contains(restarted, "charg"));
    const std::string replaced = commandsWhileTheLimitHolds(installed, daemonEnds);
    CHECK(contains(replaced, "put system dual_screen_display_mode 0"));
    CHECK(!contains(replaced, "charg"));

    commandsWhileTheLimitHolds(gone, appEnds);
    const std::string uninstalled = commandsWhileTheLimitHolds(gone, daemonEnds);
    CHECK(contains(uninstalled, "put system is_charging_separation 0"));
    CHECK(contains(uninstalled, "put system charging_limit_power_limit 18"));
    CHECK(contains(uninstalled, "put system percent_80_charge_limit 0"));
}

void installFakeProcSeams(DaemonContext& ctx) {
    ctx.clockOp = fakeClock;
    ctx.readProcCmdlineOp = fakeReadProcCmdline;
    ctx.readProcStateOp = fakeReadProcState;
    ctx.findPidsOp = fakeFindPids;
    ctx.killOp = fakeKillPid;
}

bool waitForVerifyDone(DaemonContext& ctx, uint64_t expected, int timeoutMs = 5'000) {
    std::unique_lock<std::mutex> lock(ctx.mu);
    return ctx.cv.wait_for(lock, std::chrono::milliseconds(timeoutMs), [&]() {
        return ctx.verifyDone >= expected;
    });
}

void testStockActiveRunningSkipsDumpsysAndCachesPid() {
    Harness h;
    installFakeProcSeams(h.ctx);
    setSuppressionActive(h.ctx, false);
    const std::string pkg = h.ctx.stockPkg;
    {
        std::lock_guard<std::mutex> l(fakes.mu);
        fakes.fakeProcs[4242] = {pkg, 'S'};
        fakes.tccRunning = false;
    }

    // Key-down: scans /proc once, caches PID even with takeover off, skips dumpsys.
    CHECK(isStockAssistantActive(h.ctx));
    CHECK(fakes.tccCalls == 0);
    CHECK(fakes.findPidsCalls == 1);
    CHECK(h.ctx.cachedStockPid == 4242);

    // Key-up: hits cachedStockPid directly with 0 dumpsys calls and 0 /proc scans.
    CHECK(isStockAssistantActive(h.ctx));
    CHECK(fakes.tccCalls == 0);
    CHECK(fakes.findPidsCalls == 1);

    // Process respawned under a new PID: falls back to /proc scan, updates cache, still skips dumpsys.
    {
        std::lock_guard<std::mutex> l(fakes.mu);
        fakes.fakeProcs.erase(4242);
        fakes.fakeProcs[5151] = {pkg, 'S'};
        fakes.tccRunning = true;
    }
    CHECK(isStockAssistantActive(h.ctx));
    CHECK(fakes.tccCalls == 0);
    CHECK(fakes.findPidsCalls == 2);
    CHECK(h.ctx.cachedStockPid == 5151);

    CHECK(isStockAssistantActive(h.ctx));
    CHECK(fakes.tccCalls == 0);
    CHECK(fakes.findPidsCalls == 2);
}

void testWakeUnlockReusesVerifiedCleanCacheWithinTtl() {
    Harness h;
    installFakeProcSeams(h.ctx);
    const std::string pkg = h.ctx.stockPkg;
    {
        std::lock_guard<std::mutex> l(fakes.mu);
        fakes.fakeProcs[4242] = {pkg, 'T'};
        fakes.tccRunning = false;
        fakes.fakeNowMs = 10'000;
    }
    {
        std::lock_guard<std::mutex> lock(h.ctx.mu);
        h.ctx.cachedStockPid = 4242;
    }

    CHECK(setStockFrozenForBroadcast(h.ctx, false, true));
    CHECK(setStockFrozenForBroadcast(h.ctx, true));
    CHECK(waitForVerifyDone(h.ctx, 1));
    CHECK(fakes.tccCalls == 1);
    CHECK(fakes.findPidsCalls == 0);
    {
        std::lock_guard<std::mutex> lock(h.ctx.mu);
        CHECK(h.ctx.verifiedCleanPid == 4242);
        CHECK(h.ctx.verifiedCleanAtMs == 10'000);
    }

    // Post-wake check 500 ms later reuses the verified-clean state: 0 dumpsys, 0 /proc scans.
    {
        std::lock_guard<std::mutex> l(fakes.mu);
        fakes.fakeNowMs = 10'500;
    }
    CHECK(!isStockAssistantActive(h.ctx));
    CHECK(fakes.tccCalls == 1);
    CHECK(fakes.findPidsCalls == 0);

    // Still valid just before the 2 s TTL boundary.
    {
        std::lock_guard<std::mutex> l(fakes.mu);
        fakes.fakeNowMs = 11'999;
    }
    CHECK(!isStockAssistantActive(h.ctx));
    CHECK(fakes.tccCalls == 1);
    CHECK(fakes.findPidsCalls == 0);
}

void testVerifiedCleanCacheNeverMasksTccServicesAfterThawOrExpiry() {
    // 1) Thaw clears verified-clean; a stopped ('T') PID with TccServices running after thaw
    //    without a clean verify must still run dumpsys and report active.
    {
        Harness h;
        installFakeProcSeams(h.ctx);
        const std::string pkg = h.ctx.stockPkg;
        {
            std::lock_guard<std::mutex> l(fakes.mu);
            fakes.fakeProcs[4242] = {pkg, 'T'};
            fakes.tccRunning = false;
            fakes.fakeNowMs = 10'000;
        }
        {
            std::lock_guard<std::mutex> lock(h.ctx.mu);
            h.ctx.cachedStockPid = 4242;
        }

        CHECK(setStockFrozenForBroadcast(h.ctx, false, true));
        CHECK(setStockFrozenForBroadcast(h.ctx, true));
        CHECK(waitForVerifyDone(h.ctx, 1));
        CHECK(h.ctx.verifiedCleanPid == 4242);

        // Next thaw clears the cache immediately.
        CHECK(setStockFrozenForBroadcast(h.ctx, false, true));
        {
            std::lock_guard<std::mutex> lock(h.ctx.mu);
            CHECK(h.ctx.verifiedCleanPid == -1);
            CHECK(h.ctx.verifiedCleanAtMs == 0);
        }

        // Simulate TccServices starting during thaw and remaining registered after SIGSTOP before verify completes.
        {
            std::lock_guard<std::mutex> l(fakes.mu);
            fakes.fakeProcs[4242].second = 'T';
            fakes.tccRunning = true;
            fakes.fakeNowMs = 10'200;
        }
        {
            std::lock_guard<std::mutex> lock(h.ctx.mu);
            h.ctx.broadcastThawed = false;
        }
        int tccBefore = fakes.tccCalls;
        CHECK(isStockAssistantActive(h.ctx));
        CHECK(fakes.tccCalls == tccBefore + 1);
    }

    // 2) After the 2 s TTL expires, a stopped PID must re-run dumpsys and detect TccServices.
    {
        Harness h;
        installFakeProcSeams(h.ctx);
        const std::string pkg = h.ctx.stockPkg;
        {
            std::lock_guard<std::mutex> l(fakes.mu);
            fakes.fakeProcs[4242] = {pkg, 'T'};
            fakes.tccRunning = false;
            fakes.fakeNowMs = 20'000;
        }
        {
            std::lock_guard<std::mutex> lock(h.ctx.mu);
            h.ctx.cachedStockPid = 4242;
        }
        requestStockVerify(h.ctx);
        CHECK(waitForVerifyDone(h.ctx, 1));
        CHECK(h.ctx.verifiedCleanPid == 4242);

        {
            std::lock_guard<std::mutex> l(fakes.mu);
            fakes.fakeNowMs = 22'000;
            fakes.tccRunning = true;
        }
        int tccBefore = fakes.tccCalls;
        CHECK(isStockAssistantActive(h.ctx));
        CHECK(fakes.tccCalls == tccBefore + 1);
        {
            std::lock_guard<std::mutex> lock(h.ctx.mu);
            CHECK(h.ctx.verifiedCleanPid == -1);
            CHECK(h.ctx.verifiedCleanAtMs == 0);
        }
    }

    // 3) Suppression-off, resume, and dirty verifyRequested each clear verified-clean.
    {
        Harness h;
        installFakeProcSeams(h.ctx);
        const std::string pkg = h.ctx.stockPkg;
        {
            std::lock_guard<std::mutex> l(fakes.mu);
            fakes.fakeProcs[4242] = {pkg, 'T'};
            fakes.tccRunning = false;
            fakes.fakeNowMs = 30'000;
        }
        {
            std::lock_guard<std::mutex> lock(h.ctx.mu);
            h.ctx.cachedStockPid = 4242;
        }

        requestStockVerify(h.ctx);
        CHECK(waitForVerifyDone(h.ctx, 1));
        CHECK(h.ctx.verifiedCleanPid == 4242);

        setSuppressionActive(h.ctx, false);
        {
            std::lock_guard<std::mutex> lock(h.ctx.mu);
            CHECK(h.ctx.verifiedCleanPid == -1);
            CHECK(h.ctx.verifiedCleanAtMs == 0);
        }

        setSuppressionActive(h.ctx, true);
        requestStockVerify(h.ctx);
        CHECK(waitForVerifyDone(h.ctx, 2));
        CHECK(h.ctx.verifiedCleanPid == 4242);

        CHECK(resumeStockAndWait(h.ctx));
        {
            std::lock_guard<std::mutex> lock(h.ctx.mu);
            CHECK(h.ctx.verifiedCleanPid == -1);
            CHECK(h.ctx.verifiedCleanAtMs == 0);
        }

        requestStockVerify(h.ctx);
        CHECK(waitForVerifyDone(h.ctx, 3));
        CHECK(h.ctx.verifiedCleanPid == 4242);

        // Dirty verifyRequested clears verified-clean and re-suppresses.
        {
            std::lock_guard<std::mutex> l(fakes.mu);
            fakes.tccRunning = true;
        }
        requestStockVerify(h.ctx);
        CHECK(waitForVerifyDone(h.ctx, 4));
        CHECK(waitForLog("suppress-start"));
        {
            std::lock_guard<std::mutex> lock(h.ctx.mu);
            CHECK(h.ctx.verifiedCleanPid == -1);
            CHECK(h.ctx.verifiedCleanAtMs == 0);
        }
    }

    // 4) A thaw arriving while verifyRequested is in flight prevents stale caching even if refrozen before verify finishes.
    {
        Harness h;
        installFakeProcSeams(h.ctx);
        const std::string pkg = h.ctx.stockPkg;
        {
            std::lock_guard<std::mutex> l(fakes.mu);
            fakes.fakeProcs[4242] = {pkg, 'T'};
            fakes.tccRunning = false;
            fakes.tccBlocks = true;
            fakes.fakeNowMs = 40'000;
        }
        {
            std::lock_guard<std::mutex> lock(h.ctx.mu);
            h.ctx.cachedStockPid = 4242;
        }

        requestStockVerify(h.ctx);
        {
            std::unique_lock<std::mutex> l(fakes.mu);
            CHECK(fakes.cv.wait_for(l, std::chrono::milliseconds(3'000), []() { return fakes.tccEntered; }));
        }

        // Thaw bumps stockVerifyGeneration; even if broadcastThawed flips back before tccRunningOp returns,
        // the in-flight verify result is stale and must not populate verifiedCleanPid.
        CHECK(setStockFrozenForBroadcast(h.ctx, false, false));
        {
            std::lock_guard<std::mutex> l(fakes.mu);
            fakes.fakeProcs[4242].second = 'T';
        }
        {
            std::lock_guard<std::mutex> lock(h.ctx.mu);
            h.ctx.broadcastThawed = false;
        }
        {
            std::lock_guard<std::mutex> l(fakes.mu);
            fakes.releaseTcc = true;
            fakes.cv.notify_all();
        }
        CHECK(waitForVerifyDone(h.ctx, 1));
        {
            std::lock_guard<std::mutex> lock(h.ctx.mu);
            CHECK(h.ctx.verifiedCleanPid == -1);
            CHECK(h.ctx.verifiedCleanAtMs == 0);
        }
    }
}

// Ends the pause that a takeover left, so the next tick looks again. Returns the next pause, or the time to the next look.
int64_t tickStockCheck(DaemonContext& ctx) {
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        ctx.nextStockCheckAtMs = nowMonotonicMs() - 1;
        ctx.takeoverPauseUntilMs = 0;
    }
    int64_t now = nowMonotonicMs();
    tickTimers(ctx, now);
    std::unique_lock<std::mutex> lock(ctx.mu);
    ctx.cv.wait_for(lock, std::chrono::seconds(3), [&]() { return ctx.suppressDone >= ctx.suppressRequested; });
    return std::max(ctx.nextStockCheckAtMs, ctx.takeoverPauseUntilMs) - now;
}

void takeOver(DaemonContext& ctx, const std::string& pkg, pid_t pid, char state) {
    {
        std::lock_guard<std::mutex> l(fakes.mu);
        fakes.fakeProcs[pid] = {pkg, state};
    }
    std::lock_guard<std::mutex> lock(ctx.mu);
    ctx.everRegistered = true;
    ctx.controlFd = 1000;
    ctx.interactive = true;
    ctx.suppressionActive = true;
    ctx.replaceStockPreferred = true;
    ctx.cachedStockPid = pid;
}

// An app that starts AYN's panel over and over: Voimathor keeps at it, and counts for the bug report.
void testAStockPanelThatKeepsComingBackIsNeverLeftAloneForLong() {
    Harness h;
    installFakeProcSeams(h.ctx);
    const std::string pkg = h.ctx.stockPkg;
    takeOver(h.ctx, pkg, 4242, 'T');
    CHECK(tickStockCheck(h.ctx) == kStockMonitorIntervalMs);
    CHECK(h.ctx.stockReturns == 0);

    int64_t longest = 0;
    {
        std::lock_guard<std::mutex> l(fakes.mu);
        fakes.fakeProcs.erase(4242);
        fakes.fakeProcs[5151] = {pkg, 'S'};
    }
    for (int i = 0; i < 8; ++i) longest = std::max(longest, tickStockCheck(h.ctx));
    CHECK(longest <= 30'000);
    CHECK(h.ctx.stockReturns == 8);
    CHECK(h.ctx.suppressRequested == 8);
    CHECK(h.ctx.lastStockReturn == StockReturn::NewProcess);
    {
        std::lock_guard<std::mutex> l(fakes.mu);
        fakes.fakeProcs.clear();
    }
    tickStockCheck(h.ctx);
    CHECK(h.ctx.lastStockReturn == StockReturn::NoProcess);
    std::lock_guard<std::mutex> lock(h.ctx.mu);
    h.ctx.controlFd = -1;
}

// The app says it with every press of the AYN button, which is when two panels would open.
void testAPressLooksAtOnceEvenDuringAPause() {
    Harness h;
    installFakeProcSeams(h.ctx);
    takeOver(h.ctx, h.ctx.stockPkg, 4242, 'S');
    {
        std::lock_guard<std::mutex> lock(h.ctx.mu);
        h.ctx.nextStockCheckAtMs = nowMonotonicMs() + 5'000;
        h.ctx.takeoverPauseUntilMs = nowMonotonicMs() + 30'000;
        h.ctx.cachedStockPid = 4141;
    }
    setSuppressionActive(h.ctx, true);
    CHECK(computePollTimeoutMs(h.ctx, nowMonotonicMs()) == 0);
    tickTimers(h.ctx, nowMonotonicMs());
    CHECK(h.ctx.stockReturns == 1);
    CHECK(h.ctx.suppressRequested == 1);

    // The first time it is said a suppression follows by itself.
    {
        std::lock_guard<std::mutex> lock(h.ctx.mu);
        h.ctx.suppressionActive = false;
    }
    setSuppressionActive(h.ctx, true);
    CHECK(computePollTimeoutMs(h.ctx, nowMonotonicMs()) > 0);
    std::lock_guard<std::mutex> lock(h.ctx.mu);
    h.ctx.controlFd = -1;
}

// Killing it again would take away the process that the running suppression waits for.
void testACheckDoesNotDisturbARunningSuppression() {
    Harness h;
    installFakeProcSeams(h.ctx);
    takeOver(h.ctx, h.ctx.stockPkg, 4242, 'S');
    h.ctx.cachedStockPid = 4141;
    {
        std::lock_guard<std::mutex> l(fakes.mu);
        fakes.suppressBlocks = true;
    }
    requestStockSuppress(h.ctx);
    {
        std::lock_guard<std::mutex> lock(h.ctx.mu);
        h.ctx.nextStockCheckAtMs = nowMonotonicMs() - 1;
    }
    tickTimers(h.ctx, nowMonotonicMs());
    {
        std::lock_guard<std::mutex> lock(h.ctx.mu);
        CHECK(h.ctx.suppressRequested == 1);
        CHECK(h.ctx.stockReturns == 0);
        h.ctx.controlFd = -1;
    }
    std::lock_guard<std::mutex> l(fakes.mu);
    fakes.releaseSuppress = true;
    fakes.cv.notify_all();
}

char stateOf(pid_t pid) { return fakeReadProcState(pid); }

void putProcess(const std::string& pkg, pid_t pid, char state) {
    std::lock_guard<std::mutex> l(fakes.mu);
    fakes.fakeProcs.clear();
    if (pid > 0) fakes.fakeProcs[pid] = {pkg, state};
}

// Android starts a new process with its panel ready to open. That can happen during a wake as well, when stock runs for the broadcast.
void testAProcessThatEndedDuringABroadcastIsReplacedAtOnce() {
    Harness h;
    installFakeProcSeams(h.ctx);
    h.ctx.clockOp = nowMonotonicMs;
    takeOver(h.ctx, h.ctx.stockPkg, 4242, 'T');
    CHECK(setStockFrozenForBroadcast(h.ctx, false, true));
    putProcess(h.ctx.stockPkg, 5151, 'S');
    tickStockCheck(h.ctx);
    CHECK(h.ctx.suppressRequested == 1);
    CHECK(computePollTimeoutMs(h.ctx, nowMonotonicMs()) > 1'000);

    // The one that only runs for the broadcast is left alone.
    putProcess(h.ctx.stockPkg, 5151, 'S');
    {
        std::lock_guard<std::mutex> lock(h.ctx.mu);
        h.ctx.cachedStockPid = 5151;
    }
    tickStockCheck(h.ctx);
    CHECK(h.ctx.suppressRequested == 1);
    CHECK(stateOf(5151) == 'S');
    std::lock_guard<std::mutex> lock(h.ctx.mu);
    h.ctx.controlFd = -1;
}

// It has no panel to open: only a new process has. Killing it would give Android a reason to start one.
void testAProcessThatWasWokenIsStoppedAgainAndNotKilled() {
    Harness h;
    installFakeProcSeams(h.ctx);
    takeOver(h.ctx, h.ctx.stockPkg, 4242, 'S');
    tickStockCheck(h.ctx);
    CHECK(waitForVerifyDone(h.ctx, 1));
    CHECK(stateOf(4242) == 'T');
    CHECK(h.ctx.suppressRequested == 0);
    CHECK(h.ctx.lastStockReturn == StockReturn::RunsAgain);
    CHECK(countLog("suppress-start") == 0);

    // Unless its service was started meanwhile.
    putProcess(h.ctx.stockPkg, 4242, 'S');
    {
        std::lock_guard<std::mutex> l(fakes.mu);
        fakes.tccRunning = true;
    }
    tickStockCheck(h.ctx);
    CHECK(waitForVerifyDone(h.ctx, 2));
    CHECK(countLog("suppress-start") == 1);
    std::lock_guard<std::mutex> lock(h.ctx.mu);
    h.ctx.controlFd = -1;
}

// Between two takeovers a new process must not answer the button for half a minute, or open on presses it slept through.
void testDuringAPauseANewProcessIsStoppedAndNeverWoken() {
    Harness h;
    installFakeProcSeams(h.ctx);
    h.ctx.clockOp = nowMonotonicMs;
    takeOver(h.ctx, h.ctx.stockPkg, 4242, 'T');
    pid_t pid = 5000;
    for (int i = 0; i < 4; ++i) {
        putProcess(h.ctx.stockPkg, ++pid, 'S');
        tickStockCheck(h.ctx);
    }
    CHECK(h.ctx.suppressRequested == 4);
    putProcess(h.ctx.stockPkg, ++pid, 'S');
    int64_t now = nowMonotonicMs();
    int64_t end = now + 10'000;
    while (now < end && stateOf(pid) != 'T') {
        now += std::max(1, computePollTimeoutMs(h.ctx, now));
        tickTimers(h.ctx, now);
    }
    CHECK(now < end);
    CHECK(h.ctx.suppressRequested == 4);

    CHECK(setStockFrozenForBroadcast(h.ctx, false, true));
    CHECK(stateOf(pid) == '\0');
    std::unique_lock<std::mutex> lock(h.ctx.mu);
    CHECK(h.ctx.cv.wait_for(lock, std::chrono::seconds(3), [&]() { return h.ctx.suppressDone == 5; }));
    h.ctx.controlFd = -1;
}

// The takeover that a check after a broadcast starts is one too.
void testACheckDoesNotDisturbATakeoverAfterABroadcast() {
    Harness h;
    installFakeProcSeams(h.ctx);
    takeOver(h.ctx, h.ctx.stockPkg, 4242, 'T');
    blockSuppress();
    {
        std::lock_guard<std::mutex> l(fakes.mu);
        fakes.tccRunning = true;
    }
    requestStockVerify(h.ctx);
    CHECK(waitForLog("suppress-start"));
    putProcess(h.ctx.stockPkg, 5151, 'S');
    {
        std::lock_guard<std::mutex> lock(h.ctx.mu);
        h.ctx.nextStockCheckAtMs = nowMonotonicMs() - 1;
    }
    tickTimers(h.ctx, nowMonotonicMs());
    {
        std::lock_guard<std::mutex> lock(h.ctx.mu);
        CHECK(h.ctx.suppressRequested == 0);
        h.ctx.controlFd = -1;
    }
    releaseSuppress();
}

// The player's own choice, or a setup that isn't finished: then AYN's panel is the only one, and must go on running.
void testAStockPanelThatThePlayerWantsIsNeverStopped() {
    for (bool preferred : {true, false}) {
        Harness h;
        installFakeProcSeams(h.ctx);
        takeOver(h.ctx, h.ctx.stockPkg, 4242, 'S');
        h.ctx.replaceStockPreferred = preferred;
        h.ctx.suppressionActive = !preferred;
        tickStockCheck(h.ctx);
        CHECK(stateOf(4242) == 'S');
        putProcess(h.ctx.stockPkg, 5151, 'S');
        for (int i = 0; i < 3; ++i) tickStockCheck(h.ctx);
        CHECK(stateOf(5151) == 'S');
        CHECK(h.ctx.suppressRequested == 0);
        std::lock_guard<std::mutex> lock(h.ctx.mu);
        h.ctx.controlFd = -1;
    }
}

// With a real process: its end wakes the loop, which then looks at once instead of up to 5 s later.
void testTheEndOfTheStoppedProcessWakesTheLoop() {
    Harness h;
    pid_t child = fork();
    if (child == 0) {
        pause();
        _exit(0);
    }
    takeOver(h.ctx, h.ctx.stockPkg, child, 'T');
    {
        std::lock_guard<std::mutex> lock(h.ctx.mu);
        h.ctx.nextStockCheckAtMs = nowMonotonicMs() + 5'000;
    }
    int fd = watchStock(h.ctx);
    CHECK(fd >= 0);
    CHECK(watchStock(h.ctx) == fd);
    struct pollfd p {fd, POLLIN, 0};
    CHECK(poll(&p, 1, 0) == 0);
    kill(child, SIGKILL);
    CHECK(poll(&p, 1, 3'000) == 1);
    onStockEnded(h.ctx, nowMonotonicMs());
    waitpid(child, nullptr, 0);
    CHECK(computePollTimeoutMs(h.ctx, nowMonotonicMs()) == 0);
    CHECK(watchStock(h.ctx) == -1);  // Once, or the loop would spin on it.
    tickTimers(h.ctx, nowMonotonicMs());
    CHECK(h.ctx.suppressRequested == 1);

    // With the screen off nobody is woken for it.
    pid_t other = fork();
    if (other == 0) {
        pause();
        _exit(0);
    }
    CHECK(waitForLog("suppress-end"));
    for (int i = 0; i < 500 && h.ctx.takeoverRunning; ++i) sleepMs(2);
    {
        std::lock_guard<std::mutex> lock(h.ctx.mu);
        h.ctx.cachedStockPid = other;
        h.ctx.interactive = false;
    }
    CHECK(watchStock(h.ctx) == -1);
    kill(other, SIGKILL);
    waitpid(other, nullptr, 0);
    std::lock_guard<std::mutex> lock(h.ctx.mu);
    h.ctx.controlFd = -1;
}

void testAynButtonBit() {
    uint8_t bits[KEY_MAX / 8 + 1] = {};
    CHECK(!isKeyBitSet(bits, KEY_F24));
    bits[24] = 1 << 1;  // F23, its neighbour.
    CHECK(!isKeyBitSet(bits, KEY_F24));
    bits[24] = 1 << 2;
    CHECK(isKeyBitSet(bits, KEY_F24));
}

// Started with this, the test binary only waits: a process that stands in for the stock panel.
constexpr char kStandStill[] = "stand-still";

// A process with the command line of a stock panel, and a second one as soon as the first has ended, as Android does it.
struct FakeStock {
    // With the process number, or two runs on one machine stop each other's stand-in.
    const std::string pkg = "com.example.fake.stock" + std::to_string(getpid());
    std::atomic<pid_t> second{-1};
    std::thread android;

    FakeStock() {
        pid_t first = start();
        for (int i = 0; i < 1'000 && findPidsByCmdline(pkg).empty(); ++i) sleepMs(2);
        android = std::thread([this, first]() {
            if (first > 0) waitpid(first, nullptr, 0);
            second = start();
        });
    }

    pid_t start() const {
        pid_t pid = fork();
        if (pid == 0) {
            execl("/proc/self/exe", pkg.c_str(), kStandStill, static_cast<char*>(nullptr));
            _exit(127);
        }
        CHECK(pid > 0);
        return pid;
    }

    ~FakeStock() {
        for (pid_t p : findPidsByCmdline(pkg)) kill(p, SIGKILL);
        android.join();
        if (second <= 0) return;
        kill(second, SIGKILL);
        waitpid(second, nullptr, 0);
    }
};

// Android waits up to 10 s for a stopped receiver, so a takeover must not stop stock while a screen broadcast is on its way.
void testATakeoverLeavesStockRunningDuringABroadcast(bool stoppedFirst) {
    FakeStock stock;
    DaemonContext ctx;
    ctx.stockPkg = stock.pkg;
    ctx.suppressionActive = true;
    bool taken = false;
    std::thread takeover([&]() { taken = suppressStockAssistant(ctx, ctx.stockEpoch.load()); });
    auto ready = [&]() {
        return stock.second > 0 && readProcCmdline(stock.second) == stock.pkg &&
               (!stoppedFirst || readProcState(stock.second) == 'T');
    };
    for (int i = 0; i < 10'000 && !ready(); ++i) sleepMs(1);
    CHECK(ready());
    CHECK(setStockFrozenForBroadcast(ctx, false, true));
    takeover.join();
    CHECK(taken);
    CHECK(ctx.cachedStockPid == stock.second);
    CHECK(readProcCmdline(stock.second) == stock.pkg);
    CHECK(readProcState(stock.second) != 'T');
    CHECK(ctx.broadcastThawed);
    CHECK(ctx.broadcastRefreezeAtMs > 0);

    CHECK(setStockFrozenForBroadcast(ctx, true));
    sleepMs(50);
    CHECK(readProcState(stock.second) == 'T');
    CHECK(ctx.verifyRequested);
}

}  // namespace

static int fakeIoctl(int fd, unsigned long request, void* arg) {
    if (touchCall.on) return fakeTouch(request, arg);
    ++maskCall.calls;
    maskCall.fd = fd;
    maskCall.request = request;
    memcpy(maskCall.arg, arg, sizeof(maskCall.arg));
    uint64_t codes = 0;
    memcpy(&codes, maskCall.arg + 8, sizeof(codes));
    const uint32_t type = maskCall.arg[0];
    memcpy(&maskCall.codes[type], reinterpret_cast<const void*>(codes), sizeof(codes));
    const bool fails = maskCall.fails && (maskCall.failsFor < 0 || maskCall.failsFor == static_cast<int>(type));
    errno = fails ? maskCall.fails : 0;
    return fails ? -1 : 0;
}

/** Runs in the forked child. */
static int fakeExecv(const char* path, char* const argv[]) {
    if (commandsFd < 0) return execv(path, argv);
    std::string command = strrchr(path, '/') + 1;
    for (int i = 1; argv[i]; ++i) command += std::string(" ") + argv[i];
    command += "\n";
    write(commandsFd, command.data(), command.size());
    const char* answer = contains(command, "pm list packages") ? listedPackages : contains(command, "settings get") ? "0\n" : "";
    write(STDOUT_FILENO, answer, strlen(answer));
    _exit(0);
}

static int fakePropertyGet(const char* name, char* value) {
    if (commandsFd < 0) return __system_property_get(name, value);
    const std::string prop = name;
    strcpy(value, prop == kChargeLimitProp ? "18" : prop == kChargeBoxProp ? "1" : "");
    return static_cast<int>(strlen(value));
}

/** A process with the stock panel's name, so a kill or a stop by the real functions would show. */
static void testARetroidsOwnPanelIsLeftAlone() {
    pid_t child = fork();
    if (child == 0) {
        char* const argv[] = {const_cast<char*>("com.retroidpocket.dualscreen.assistant"), const_cast<char*>("30"), nullptr};
        execv("/bin/sleep", argv);
        _exit(1);
    }
    sleepMs(100);
    DaemonContext ctx;
    ctx.stockPkg = "com.retroidpocket.dualscreen.assistant";
    ctx.leaveStockAlone = true;
    ctx.suppressionActive = true;
    ctx.cachedStockPid = child;
    CHECK(!suppressStockAssistant(ctx, ctx.stockEpoch.load()));
    CHECK(!setStockFrozenForBroadcast(ctx, true));
    CHECK(!isStockAssistantActive(ctx));
    CHECK(resumeStockAssistant(ctx));
    performStockRestore(ctx, "test");
    CHECK(!ctx.suppressionActive);
    CHECK(kill(child, 0) == 0);
    CHECK(waitpid(child, nullptr, WNOHANG | WUNTRACED) == 0);
    kill(child, SIGKILL);
    waitpid(child, nullptr, 0);
}

/** Only LineageOS starts it with these two. Without them it takes over AYN's panel on the socket it always had. */
static void testLineageHasItsOwnSocket() {
    const char* stockSocket = kSocketName;
    char install[] = "--install=1";
    char alone[] = "--leave-stock-alone";
    char socket[] = "--thor-os-socket";
    char* stock[] = {install, install};
    char* lineage[] = {install, alone, socket};
    DaemonContext ctx;
    parseArgs(2, stock, ctx);
    CHECK(std::string(kSocketName) == "voima_panel_helper_v1");
    CHECK(!ctx.leaveStockAlone);
    parseArgs(3, lineage, ctx);
    CHECK(std::string(kSocketName) == "thor_os_voima_helper_v1");
    CHECK(ctx.leaveStockAlone);
    kSocketName = stockSocket;
}

int main(int argc, char** argv) {
    if (argc > 1 && std::string(argv[1]) == kStandStill) {
        pause();
        return 0;
    }
    testARetroidsOwnPanelIsLeftAlone();
    testLineageHasItsOwnSocket();
    testKeyMaskLetsOnlyKeysAndTheDpadThrough();
    testKeyMaskReportsWhyItFailed();
    testTheFingerOnTheTopScreen();
    testParseRecentsFocusLock();
    testOnlyAPowerLevelGetsNearACommand();
    testOnlyAnUninstallGivesBackWhatTheChargeLimitSet();
    testStockActiveRunningSkipsDumpsysAndCachesPid();
    testWakeUnlockReusesVerifiedCleanCacheWithinTtl();
    testVerifiedCleanCacheNeverMasksTccServicesAfterThawOrExpiry();
    testAynButtonBit();
    testLostKeyboardConnectionReleasesEverything();
    testKeyboardRecords();
    testTouchModeFinger();
    testNoFingerStaysDown();
    testOnlyTheRealTopTouchscreenGivesItsName();
    testKeyboardKeysAndMap();
    testInputMethodRestoreDecision();
    testFocusLockResetNeedsCleanSingleScreenRead();
    testStaleDisconnectIgnoredAfterReRegistration();
    testRegisterAndUpdateWatchdogAcceptBothLegacyAndCompactPayloads();
    testReadFileAllowsProcMeminfoAndRejectsDisallowedPaths();
    testCachedFdReaderPreadAndLruEviction();
    testProcStatTruncationAndParsingHelpers();
    testReadFilesBatchSocketRoundTrip();
    testSamplePowerSocketRoundTrip();
    testRestoreCancelsInFlightSuppressAndRunsAfterIt();
    testTurningSuppressionOffResumesStockAfterInFlightSuppress();
    testResumeReportsUnverifiedFailure();
    testSuppressRequestsCoalesce();
    testRefreezeRepliesWithoutWaitingForVerification();
    testRefreezeSkipsVerificationWhenSuppressionOff();
    testAnOrderedBroadcastKeepsStockRunningUntilItsEnd();
    testABootBroadcastDoesNotWaitForStoppedStock();
    testRefreezeStopsStockOnlyWhileItIsTakenOver();
    testWorkerStopReleasesWaiters();
    testRequestAfterWorkerExitDoesNotHang();
    testDueStockCheckDoesNotSpinWhileThawed();
    testAStockPanelThatKeepsComingBackIsNeverLeftAloneForLong();
    testAPressLooksAtOnceEvenDuringAPause();
    testACheckDoesNotDisturbARunningSuppression();
    testAProcessThatEndedDuringABroadcastIsReplacedAtOnce();
    testAProcessThatWasWokenIsStoppedAgainAndNotKilled();
    testDuringAPauseANewProcessIsStoppedAndNeverWoken();
    testACheckDoesNotDisturbATakeoverAfterABroadcast();
    testTheEndOfTheStoppedProcessWakesTheLoop();
    testAStockPanelThatThePlayerWantsIsNeverStopped();
    testATakeoverLeavesStockRunningDuringABroadcast(false);
    testATakeoverLeavesStockRunningDuringABroadcast(true);
    if (failures == 0) {
        printf("voima_panel_daemon_test: all passed\n");
        return 0;
    }
    fprintf(stderr, "voima_panel_daemon_test: %d failure(s)\n", failures);
    return 1;
}
