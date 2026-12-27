// The bottom screen's keyboard and touchpad: a virtual keyboard and mouse that exist only while it is open.
// Part of voima_panel_daemon.cpp, which includes it inside its anonymous namespace after its helpers.
//
// The connection that sent OPEN_KEYBOARD stays open and carries 5-byte records: a type, then two signed 16-bit values.
// When it ends, for whatever reason, every key is released and the devices go. Unless the app said it had put the
// player's own input method back (kRecordClosed), the daemon does that too. Nothing here logs a key.
#pragma once

constexpr uint8_t kRecordKey = 1;        // Linux key code, 1 down or 0 up.
constexpr uint8_t kRecordMove = 2;       // Pointer movement: x, y.
constexpr uint8_t kRecordButton = 3;     // 0 left, 1 right, 2 middle; 1 down or 0 up.
constexpr uint8_t kRecordWheel = 4;      // 0 vertical or 1 horizontal, steps.
constexpr uint8_t kRecordReleaseAll = 5;
constexpr uint8_t kRecordClosed = 6;
constexpr size_t kRecordSize = 5;

// A keyboard that has Linux's Q key makes Android report a full hardware keyboard, and that change restarts apps. The
// Q key therefore sends this unused code, which the key map below turns back into Q.
constexpr int kStandInForQ = 183;
constexpr const char* kKeyMapSource = "/system/usr/keychars/Generic.kcm";
constexpr const char* kKeyMapParent = "/data/system/devices";
constexpr const char* kKeyMapDir = "/data/system/devices/keychars";
constexpr const char* kKeyMapFile = "/data/system/devices/keychars/Vendor_1209_Product_5601.kcm";
constexpr uint16_t kVendor = 0x1209;
constexpr uint16_t kKeyboardProduct = 0x5601;
constexpr uint16_t kMouseProduct = 0x5602;

bool isKeyboardKey(int code) {
    if (code == KEY_Q) return false;
    if (code >= KEY_ESC && code <= KEY_KPDOT) return true;      // Main block, F1 to F10 and the number pad.
    if (code >= KEY_F11 && code <= KEY_F12) return true;
    if (code >= KEY_KPENTER && code <= KEY_DELETE) return code != KEY_LINEFEED && code != KEY_SYSRQ;
    switch (code) {
        case KEY_102ND:
        case KEY_LEFTMETA:
        case KEY_BACK:
        case KEY_HOMEPAGE:
        case KEY_APPSELECT:
        case kStandInForQ:
            return true;
        default:
            return false;
    }
}

struct InputRecord {
    uint8_t type = 0;
    int16_t a = 0;
    int16_t b = 0;
};

InputRecord parseRecord(const uint8_t* p) {
    InputRecord r;
    r.type = p[0];
    r.a = static_cast<int16_t>(p[1] | (p[2] << 8));
    r.b = static_cast<int16_t>(p[3] | (p[4] << 8));
    return r;
}

// Android's own ids: package/class, never anything a command could read as an option.
bool isValidInputMethodId(const std::string& id) {
    size_t slash = id.find('/');
    if (id.size() > 256 || slash == std::string::npos || slash + 1 >= id.size()) return false;
    if (!isValidPackageName(id.substr(0, slash))) return false;
    for (char c : id.substr(slash + 1)) {
        if (!isalnum(static_cast<unsigned char>(c)) && c != '.' && c != '_' && c != '$') return false;
    }
    return true;
}

bool emitInput(int fd, uint16_t type, uint16_t code, int32_t value) {
    struct input_event e {};
    e.type = type;
    e.code = code;
    e.value = value;
    return write(fd, &e, sizeof(e)) == static_cast<ssize_t>(sizeof(e));
}

// The keys and buttons that are down, so that every one of them can be let go.
class VirtualInput {
public:
    int keyboard = -1;
    int mouse = -1;

    void apply(const InputRecord& r) {
        switch (r.type) {
            case kRecordKey:
                if (!isKeyboardKey(r.a)) return;
                set(keyboard, static_cast<uint16_t>(r.a), r.b != 0, keysDown_);
                break;
            case kRecordMove:
                if (r.a != 0) emitInput(mouse, EV_REL, REL_X, r.a);
                if (r.b != 0) emitInput(mouse, EV_REL, REL_Y, r.b);
                emitInput(mouse, EV_SYN, SYN_REPORT, 0);
                break;
            case kRecordButton:
                if (r.a < 0 || r.a > 2) return;
                set(mouse, static_cast<uint16_t>(BTN_LEFT + r.a), r.b != 0, buttonsDown_);
                break;
            case kRecordWheel:
                emitInput(mouse, EV_REL, r.a != 0 ? REL_HWHEEL : REL_WHEEL, r.b);
                emitInput(mouse, EV_SYN, SYN_REPORT, 0);
                break;
            case kRecordReleaseAll:
                releaseAll();
                break;
            default:
                break;
        }
    }

    void releaseAll() {
        releaseSet(keyboard, keysDown_);
        releaseSet(mouse, buttonsDown_);
    }

    size_t downCount() const { return keysDown_.size() + buttonsDown_.size(); }

private:
    std::vector<uint16_t> keysDown_;
    std::vector<uint16_t> buttonsDown_;

    static void set(int fd, uint16_t code, bool down, std::vector<uint16_t>& held) {
        auto it = std::find(held.begin(), held.end(), code);
        if (down == (it != held.end())) return;
        if (down) held.push_back(code);
        else held.erase(it);
        emitInput(fd, EV_KEY, code, down ? 1 : 0);
        emitInput(fd, EV_SYN, SYN_REPORT, 0);
    }

    static void releaseSet(int fd, std::vector<uint16_t>& held) {
        if (held.empty()) return;
        for (uint16_t code : held) emitInput(fd, EV_KEY, code, 0);
        emitInput(fd, EV_SYN, SYN_REPORT, 0);
        held.clear();
    }
};

int createVirtualDevice(bool isMouse) {
    int fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0) {
        LOGE("No uinput: %s", strerror(errno));
        return -1;
    }
    ioctl(fd, UI_SET_EVBIT, EV_KEY);
    if (isMouse) {
        ioctl(fd, UI_SET_EVBIT, EV_REL);
        for (int rel : {REL_X, REL_Y, REL_WHEEL, REL_HWHEEL}) ioctl(fd, UI_SET_RELBIT, rel);
        for (int b = BTN_LEFT; b <= BTN_EXTRA; b++) ioctl(fd, UI_SET_KEYBIT, b);
    } else {
        for (int code = 0; code < KEY_CNT; code++) {
            if (isKeyboardKey(code)) ioctl(fd, UI_SET_KEYBIT, code);
        }
    }
    struct uinput_setup setup {};
    setup.id.bustype = BUS_VIRTUAL;
    setup.id.vendor = kVendor;
    setup.id.product = isMouse ? kMouseProduct : kKeyboardProduct;
    setup.id.version = 1;
    strncpy(setup.name, isMouse ? "Voimathor Touchpad" : "Voimathor Keyboard", sizeof(setup.name) - 1);
    if (ioctl(fd, UI_DEV_SETUP, &setup) != 0 || ioctl(fd, UI_DEV_CREATE) != 0) {
        LOGE("Could not create a virtual device: %s", strerror(errno));
        close(fd);
        return -1;
    }
    return fd;
}

void destroyVirtualDevice(int& fd) {
    if (fd < 0) return;
    ioctl(fd, UI_DEV_DESTROY);
    close(fd);
    fd = -1;
}

// Android's own key map with the stand-in added before its first key; empty when the map looks unfamiliar.
std::string withStandInForQ(const std::string& map) {
    size_t at = map.find("\nkey ");
    if (at == std::string::npos) return {};
    return map.substr(0, at + 1) + "map key " + std::to_string(kStandInForQ) + " Q\n\n" + map.substr(at + 1);
}

void removeKeyMap() {
    if (unlink(kKeyMapFile) != 0) return;
    // Only empty folders go: this Thor's firmware has neither of them.
    rmdir(kKeyMapDir);
    rmdir(kKeyMapParent);
}

// Without the map the stand-in types nothing.
bool writeKeyMap() {
    std::string map;
    if (!readSmallFile(kKeyMapSource, map, 256 * 1024)) {
        LOGW("No key map for Q: could not read Android's: %s", strerror(errno));
        return false;
    }
    map = withStandInForQ(map);
    if (map.empty()) {
        LOGW("No key map for Q: Android's looks unfamiliar");
        return false;
    }
    // The daemon's umask would close a new folder to the system process that reads the map.
    for (const char* dir : {kKeyMapParent, kKeyMapDir}) {
        if (mkdir(dir, 0755) == 0) chmod(dir, 0755);
    }
    int fd = open(kKeyMapFile, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
    if (fd < 0) {
        LOGW("No key map for Q: could not open its file: %s", strerror(errno));
        return false;
    }
    fchmod(fd, 0644);
    ssize_t n = write(fd, map.data(), map.size());
    int error = errno;
    close(fd);
    if (n == static_cast<ssize_t>(map.size())) return true;
    LOGW("No key map for Q: wrote %zd of %zu bytes: %s", n, map.size(), n < 0 ? strerror(error) : "cut short");
    removeKeyMap();
    return false;
}

std::string selectedInputMethod() {
    auto r = runCommand({"/system/bin/settings", "get", "secure", "default_input_method"}, 3'000);
    return r.completed && r.exitCode == 0 ? trimString(r.output) : std::string();
}

// Whether a lost keyboard left ours selected, which nobody could type with. An unreadable setting counts as ours.
bool needsInputMethodRestore(const std::string& selected, const std::string& ours) {
    return selected.empty() || selected == "null" || selected == ours;
}

void restoreInputMethod(const std::string& ours, const std::string& players) {
    if (!isValidInputMethodId(ours) || !isValidInputMethodId(players) || ours == players) return;
    for (int attempt = 0; attempt < 5; attempt++) {
        if (!needsInputMethodRestore(selectedInputMethod(), ours)) break;
        LOGW("The keyboard went away without its goodbye; putting the player's input method back");
        runCommand({"/system/bin/ime", "enable", players}, 3'000);
        runCommand({"/system/bin/ime", "set", players}, 3'000);
        if (!needsInputMethodRestore(selectedInputMethod(), ours)) break;
        sleepMs(400);
    }
    runCommand({"/system/bin/ime", "disable", ours}, 3'000);
}

// Feeds records from [fd] into [input] until the connection ends. True when the app said it closed the keyboard.
bool pumpRecords(int fd, VirtualInput& input) {
    uint8_t buf[kRecordSize * 64];
    size_t have = 0;
    bool closed = false;
    while (true) {
        struct pollfd p {fd, POLLIN, 0};
        if (poll(&p, 1, -1) < 0) {
            if (errno == EINTR) continue;
            break;
        }
        ssize_t n = read(fd, buf + have, sizeof(buf) - have);
        if (n < 0 && (errno == EINTR || errno == EAGAIN)) continue;
        if (n <= 0) break;
        have += static_cast<size_t>(n);
        size_t used = 0;
        for (; used + kRecordSize <= have; used += kRecordSize) {
            InputRecord r = parseRecord(buf + used);
            if (r.type == kRecordClosed) closed = true;
            else input.apply(r);
        }
        memmove(buf, buf + used, have - used);
        have -= used;
    }
    input.releaseAll();
    return closed;
}

// Runs on its own thread for as long as the keyboard is open.
void runKeyboard(DaemonContext& ctx, int fd, uint32_t reqId, const std::vector<uint8_t>& payload) {
    PayloadReader r {payload.data(), payload.size()};
    std::string ours, players;
    if (!r.readString(ours) || !r.readString(players)) {
        sendResponse(fd, reqId, kStatusBadRequest, {});
        return;
    }
    {
        // One keyboard at a time: a newer connection ends the older one and waits for its devices to go.
        std::unique_lock<std::mutex> lock(ctx.mu);
        if (ctx.keyboardFd >= 0) shutdown(ctx.keyboardFd, SHUT_RDWR);
        ctx.cv.wait(lock, [&ctx]() { return ctx.keyboardFd < 0; });
        ctx.keyboardFd = fd;
    }
    VirtualInput input;
    bool mapped = writeKeyMap();
    input.keyboard = createVirtualDevice(false);
    input.mouse = createVirtualDevice(true);
    bool ok = input.keyboard >= 0 && input.mouse >= 0;
    std::vector<uint8_t> reply;
    appendU8(reply, mapped ? 1 : 0);
    bool closed = false;
    if (sendResponse(fd, reqId, ok ? kStatusOk : kStatusIoError, reply) && ok) closed = pumpRecords(fd, input);
    destroyVirtualDevice(input.keyboard);
    destroyVirtualDevice(input.mouse);
    removeKeyMap();
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        ctx.keyboardFd = -1;
        ctx.cv.notify_all();
    }
    if (!closed) restoreInputMethod(ours, players);
}
