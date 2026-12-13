// Host test for voima_panel_daemon.cpp: built as a static x86_64 NDK binary and run by DaemonNativeTest.
// It includes the daemon source so it exercises the real functions, with fake stock operations.

#define main voima_panel_daemon_main
#include "../../main/cpp/voima_panel_daemon.cpp"
#undef main

#include <cstdarg>

extern "C" int __android_log_print(int, const char*, const char*, ...) { return 0; }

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
    std::thread::id tccThread;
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
    std::lock_guard<std::mutex> l(fakes.mu);
    fakes.tccThread = std::this_thread::get_id();
    fakes.log.push_back("tcc-check");
    fakes.cv.notify_all();
    return fakes.tccRunning;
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
    appendU8(p, 0);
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

}  // namespace

int main() {
    testFocusLockResetNeedsCleanSingleScreenRead();
    testStaleDisconnectIgnoredAfterReRegistration();
    testRestoreCancelsInFlightSuppressAndRunsAfterIt();
    testTurningSuppressionOffResumesStockAfterInFlightSuppress();
    testResumeReportsUnverifiedFailure();
    testSuppressRequestsCoalesce();
    testRefreezeRepliesWithoutWaitingForVerification();
    testRefreezeSkipsVerificationWhenSuppressionOff();
    testWorkerStopReleasesWaiters();
    testRequestAfterWorkerExitDoesNotHang();
    if (failures == 0) {
        printf("voima_panel_daemon_test: all passed\n");
        return 0;
    }
    fprintf(stderr, "voima_panel_daemon_test: %d failure(s)\n", failures);
    return 1;
}
