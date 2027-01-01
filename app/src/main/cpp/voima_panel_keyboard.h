// The bottom screen's keyboard and touchpad: a virtual keyboard and mouse that exist only while it is open, and a virtual
// touchscreen while its touchpad is in touch mode.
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
constexpr uint8_t kRecordTouch = 7;        // The finger is at x, y, each 0 to kTouchMax over the upright screen.
constexpr uint8_t kRecordTouchUp = 8;
constexpr uint8_t kRecordTouchScreen = 10;  // 1 makes the touchscreen, 0 removes it. 9 was one with another name: see DaemonProtocol.kt.
constexpr size_t kRecordSize = 5;

// Not the size of either real touchscreen: the app finds the top one by its size.
constexpr int kTouchMax = 32767;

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
constexpr uint16_t kTouchProduct = 0x5603;

bool isKeyboardKey(int code) {
    if (code == KEY_Q) return false;
    if (code >= KEY_ESC && code <= KEY_KPDOT) return true;      // Main block, F1 to F10 and the number pad.
    if (code >= KEY_F11 && code <= KEY_F12) return true;
    if (code >= KEY_KPENTER && code <= KEY_DELETE) return code != KEY_LINEFEED && code != KEY_SYSRQ;
    switch (code) {
        case KEY_102ND:
        case KEY_KPEQUAL:
        case KEY_KPCOMMA:
        case KEY_KPLEFTPAREN:
        case KEY_KPRIGHTPAREN:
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

enum class VirtualDevice { Keyboard, Mouse, Touchscreen };
int createVirtualDevice(VirtualDevice kind);
void destroyVirtualDevice(int& fd);

// The keys, buttons and finger that are down, so that every one of them can be let go.
class VirtualInput {
public:
    int keyboard = -1;
    int mouse = -1;
    int touch = -1;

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
            case kRecordTouch:
                touchAt(r.a, r.b);
                break;
            case kRecordTouchUp:
                liftFinger();
                break;
            case kRecordTouchScreen:
                if (r.a != 0) {
                    if (touch < 0) touch = createVirtualDevice(VirtualDevice::Touchscreen);
                } else {
                    liftFinger();
                    destroyVirtualDevice(touch);
                }
                break;
            default:
                break;
        }
    }

    void releaseAll() {
        releaseSet(keyboard, keysDown_);
        releaseSet(mouse, buttonsDown_);
        liftFinger();
    }

    size_t downCount() const { return keysDown_.size() + buttonsDown_.size() + (fingerDown_ ? 1 : 0); }

private:
    std::vector<uint16_t> keysDown_;
    std::vector<uint16_t> buttonsDown_;
    bool fingerDown_ = false;

    void touchAt(int16_t x, int16_t y) {
        if (touch < 0 || x < 0 || y < 0) return;
        if (!fingerDown_) emitInput(touch, EV_ABS, ABS_MT_TRACKING_ID, 1);
        emitInput(touch, EV_ABS, ABS_MT_POSITION_X, x);
        emitInput(touch, EV_ABS, ABS_MT_POSITION_Y, y);
        if (!fingerDown_) emitInput(touch, EV_KEY, BTN_TOUCH, 1);
        emitInput(touch, EV_SYN, SYN_REPORT, 0);
        fingerDown_ = true;
    }

    void liftFinger() {
        if (!fingerDown_) return;
        emitInput(touch, EV_ABS, ABS_MT_TRACKING_ID, -1);
        emitInput(touch, EV_KEY, BTN_TOUCH, 0);
        emitInput(touch, EV_SYN, SYN_REPORT, 0);
        fingerDown_ = false;
    }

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

// The Thor's Android goes by the exact name of the touchscreen: only one called like the real top one covers the whole screen and is
// turned along with it. With any other name it drops each touch past 1080 pixels to the right and never turns the rest. Ours is told
// apart by its vendor, product and size.
constexpr const char* kThorTouchName = "fts_ts";

// By the long side of the top screen; the bottom one's is 1240. A touchscreen says one more or the last pixel. A virtual one is ours or
// another app's, such as a key mapper's.
bool isTopTouchscreen(const struct input_id& id, int maxX, int maxY) {
    const int longSide = std::max(maxX, maxY);
    return id.bustype != BUS_VIRTUAL && id.bustype != BUS_USB && id.bustype != BUS_BLUETOOTH && (longSide == 1919 || longSide == 1920);
}

// Other firmware can have another name for it, so it is asked for each time touch mode begins.
std::string topTouchscreenName() {
    std::string name;
    DIR* dir = opendir("/dev/input");
    if (!dir) return kThorTouchName;
    while (name.empty()) {
        const dirent* entry = readdir(dir);
        if (!entry) break;
        if (strncmp(entry->d_name, "event", 5) != 0) continue;
        int fd = openat(dirfd(dir), entry->d_name, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
        if (fd < 0) continue;
        struct input_id id {};
        struct input_absinfo x {}, y {};
        char text[UINPUT_MAX_NAME_SIZE] = {};
        if (ioctl(fd, EVIOCGABS(ABS_MT_POSITION_X), &x) >= 0 && ioctl(fd, EVIOCGABS(ABS_MT_POSITION_Y), &y) >= 0 &&
            ioctl(fd, EVIOCGID, &id) >= 0 && isTopTouchscreen(id, x.maximum, y.maximum) &&
            ioctl(fd, EVIOCGNAME(sizeof(text) - 1), text) >= 0) name = text;
        close(fd);
    }
    closedir(dir);
    return name.empty() ? kThorTouchName : name;
}

// Android gives a touchscreen that isn't on USB or Bluetooth to display 0.
void setUpTouchscreen(int fd) {
    ioctl(fd, UI_SET_EVBIT, EV_ABS);
    ioctl(fd, UI_SET_PROPBIT, INPUT_PROP_DIRECT);
    ioctl(fd, UI_SET_KEYBIT, BTN_TOUCH);
    // Android reads slots only from a touchscreen with more than one.
    const std::pair<int, int> axes[] = {{ABS_MT_SLOT, 1}, {ABS_MT_TRACKING_ID, 65535}, {ABS_MT_POSITION_X, kTouchMax}, {ABS_MT_POSITION_Y, kTouchMax}};
    for (const auto& [axis, max] : axes) {
        struct uinput_abs_setup abs {};
        abs.code = static_cast<uint16_t>(axis);
        abs.absinfo.maximum = max;
        ioctl(fd, UI_SET_ABSBIT, axis);
        ioctl(fd, UI_ABS_SETUP, &abs);
    }
}

int createVirtualDevice(VirtualDevice kind) {
    int fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0) {
        LOGE("No uinput: %s", strerror(errno));
        return -1;
    }
    ioctl(fd, UI_SET_EVBIT, EV_KEY);
    if (kind == VirtualDevice::Mouse) {
        ioctl(fd, UI_SET_EVBIT, EV_REL);
        for (int rel : {REL_X, REL_Y, REL_WHEEL, REL_HWHEEL}) ioctl(fd, UI_SET_RELBIT, rel);
        for (int b = BTN_LEFT; b <= BTN_EXTRA; b++) ioctl(fd, UI_SET_KEYBIT, b);
    } else if (kind == VirtualDevice::Touchscreen) {
        setUpTouchscreen(fd);
    } else {
        for (int code = 0; code < KEY_CNT; code++) {
            if (isKeyboardKey(code)) ioctl(fd, UI_SET_KEYBIT, code);
        }
    }
    struct uinput_setup setup {};
    setup.id.bustype = BUS_VIRTUAL;
    setup.id.vendor = kVendor;
    setup.id.product = kind == VirtualDevice::Mouse ? kMouseProduct : kind == VirtualDevice::Touchscreen ? kTouchProduct : kKeyboardProduct;
    setup.id.version = 1;
    const std::string name =
        kind == VirtualDevice::Mouse ? "Voimathor Touchpad" : kind == VirtualDevice::Touchscreen ? topTouchscreenName() : "Voimathor Keyboard";
    strncpy(setup.name, name.c_str(), sizeof(setup.name) - 1);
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

// The keypad keys the virtual keyboard borrows for Cyrillic. They are otherwise unused by the panel's layouts;
// NUMPAD_ENTER is avoided because Android treats KEYCODE_NUMPAD_ENTER as a confirm/enter key before reading unicode.
// The 19 base keys match `Scan.cyrillicBase` and `Scan.cyrillicScans` in KeyboardLayouts.kt; the first 14 also give
// the letters of `Scan.cyrillicAlt` with Alt, so the virtual keyboard needs no extra keys or scan codes.
constexpr const char* kCyrillicKeyNames[] = {
    "NUMPAD_MULTIPLY", "NUMPAD_7", "NUMPAD_8", "NUMPAD_9", "NUMPAD_SUBTRACT",
    "NUMPAD_4", "NUMPAD_5", "NUMPAD_6", "NUMPAD_ADD", "NUMPAD_1",
    "NUMPAD_2", "NUMPAD_3", "NUMPAD_0", "NUMPAD_DOT", "NUMPAD_COMMA",
    "NUMPAD_DIVIDE", "NUMPAD_EQUALS", "NUMPAD_LEFT_PAREN", "NUMPAD_RIGHT_PAREN",
};
constexpr uint16_t kCyrillicBase[] = {
    0x043E, 0x0435, 0x0430, 0x0438, 0x043D, 0x0442, 0x0441, 0x0440, 0x0432, 0x043B,
    0x043A, 0x043C, 0x0434, 0x043F, 0x0443, 0x044B, 0x044C, 0x0433, 0x0437,
};
constexpr uint16_t kCyrillicAlt[] = {
    0x0431, 0x0447, 0x0439, 0x0445, 0x0436, 0x0448, 0x044E, 0x0446, 0x0449, 0x044D, 0x0444, 0x044A, 0x0451, 0x044F,
};
constexpr size_t kCyrillicKeys = sizeof(kCyrillicKeyNames) / sizeof(kCyrillicKeyNames[0]);
constexpr size_t kCyrillicAlts = sizeof(kCyrillicAlt) / sizeof(kCyrillicAlt[0]);

uint16_t swapCyrillicCase(uint16_t c) {
    if (c == 0x0451) return 0x0401;  // ё -> Ё
    return static_cast<uint16_t>(c - 0x20);
}

std::string cyrillicKeyBlock(const char* name, uint16_t base, bool hasAlt, uint16_t alt) {
    char block[512];
    int n = snprintf(block, sizeof(block),
        "key %s {\n"
        "    label:                              '\\u%04x'\n"
        "    base:                               '\\u%04x'\n"
        "    shift, capslock:                    '\\u%04x'\n"
        "    shift+capslock:                     '\\u%04x'\n",
        name, base, base, swapCyrillicCase(base), base);
    if (hasAlt && n > 0 && static_cast<size_t>(n) < sizeof(block)) {
        int more = snprintf(block + n, sizeof(block) - static_cast<size_t>(n),
            "    alt:                                '\\u%04x'\n"
            "    alt+shift:                          '\\u%04x'\n",
            alt, swapCyrillicCase(alt));
        if (more > 0) n += more;
    }
    if (n <= 0 || static_cast<size_t>(n) + 2 >= sizeof(block)) return {};
    snprintf(block + n, sizeof(block) - static_cast<size_t>(n), "}");
    return block;
}

bool replaceKeyBlock(std::string& map, const std::string& name, const std::string& block) {
    const std::string marker = "key " + name + " {";
    size_t at = map.find(marker);
    while (at != std::string::npos && at > 0 && map[at - 1] != '\n') at = map.find(marker, at + 1);
    if (at == std::string::npos) return false;
    size_t end = map.find("\n}", at);
    if (end == std::string::npos) return false;
    map.replace(at, end + 2 - at, block);
    return true;
}

// Android's key map with the borrowed keypad keys changed to their Cyrillic letters; empty when it cannot be read.
std::string withCyrillicLetters(const std::string& map) {
    std::string out = map;
    for (size_t i = 0; i < kCyrillicKeys; i++) {
        bool hasAlt = i < kCyrillicAlts;
        std::string block = cyrillicKeyBlock(kCyrillicKeyNames[i], kCyrillicBase[i], hasAlt, hasAlt ? kCyrillicAlt[i] : 0);
        if (block.empty() || !replaceKeyBlock(out, kCyrillicKeyNames[i], block)) return {};
    }
    return out;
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
    std::string qMap = withStandInForQ(map);
    if (qMap.empty()) {
        LOGW("No key map for Q: Android's looks unfamiliar");
        return false;
    }
    map = withCyrillicLetters(qMap);
    if (map.empty()) {
        LOGW("No key map for Cyrillic: Android's key map lacks a keypad key; typing Cyrillic on the virtual keyboard will not work");
        map = qMap;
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
    input.keyboard = createVirtualDevice(VirtualDevice::Keyboard);
    input.mouse = createVirtualDevice(VirtualDevice::Mouse);
    bool ok = input.keyboard >= 0 && input.mouse >= 0;
    std::vector<uint8_t> reply;
    appendU8(reply, mapped ? 1 : 0);
    bool closed = false;
    if (sendResponse(fd, reqId, ok ? kStatusOk : kStatusIoError, reply) && ok) closed = pumpRecords(fd, input);
    destroyVirtualDevice(input.keyboard);
    destroyVirtualDevice(input.mouse);
    destroyVirtualDevice(input.touch);
    removeKeyMap();
    {
        std::lock_guard<std::mutex> lock(ctx.mu);
        ctx.keyboardFd = -1;
        ctx.cv.notify_all();
    }
    if (!closed) restoreInputMethod(ours, players);
}
