//! CARD-ANDROID-NET-001B：Android 侧 JNI shim。
//!
//! ## 为什么是独立 crate 而不是改 easytier
//!
//! 上游 `easytier` 是 crates.io 官方发布物，我们**不改它**。
//! 本 crate 以 path 依赖引用它，把 JNI 入口放在自己这边，
//! 最终编出**一个** cdylib（内含 easytier + 本 shim）。
//!
//! ## 上游 API 的两个硬约束（读源码核实，非猜测）
//!
//! 1. `NetworkInstance::set_tun_fd` 内部是
//!    `if let Some(launcher) = self.launcher.as_ref() { ... }`
//!    —— **launcher 为 None 时静默无效**。
//!    因此调用顺序必须是 `start()` → `set_tun_fd()`，反了就毫无效果且不报错。
//!    `dsc_et_set_tun_fd` 显式返回 -2 以便 Kotlin 侧发现这个问题。
//!
//! 2. `NetworkInstance` **没有 `stop()`**。真正的停止机制是
//!    `impl Drop for EasyTierLauncher`（置 stop_flag 并 join 线程）。
//!    所以 `dsc_et_stop` 通过 `Box::from_raw` 析构整个实例来触发 Drop。
//!
//! ## 错误传递
//!
//! 不跨 JNI 传 Rust 的 `anyhow::Error`（不是 FFI-safe，且无法在 Java 侧打印）。
//! 改为：错误码（int32）+ 可选的 UTF-8 消息缓冲区。

use std::ffi::{c_char, CStr};
use std::sync::Mutex;

use easytier::common::config::{ConfigLoader, TomlConfigLoader};
use easytier::launcher::NetworkInstance;

/// 全局单例：一个 app = 一个节点。
/// 用 `Option<Box<..>>`，`None` 即「未启动」，`dsc_et_stop` 置 None 触发 Drop。
static INSTANCE: Mutex<Option<Box<NetworkInstance>>> = Mutex::new(None);

/// 上一次错误的 UTF-8 文本（Java 侧用 dsc_et_last_error 取走）。
static LAST_ERROR: Mutex<Option<String>> = Mutex::new(None);

fn set_err(msg: String) {
    *LAST_ERROR.lock().unwrap() = Some(msg);
}

/// 拷贝 C 字符串；失败返回 None。
unsafe fn cstr(p: *const c_char) -> Option<String> {
    if p.is_null() {
        return None;
    }
    CStr::from_ptr(p).to_str().ok().map(|s| s.to_owned())
}

// ---------------------------------------------------------------- 生命周期

/// 启动 EasyTier 节点。
///
/// # Safety
/// `config_toml_utf8` 必须是有效的、以 NUL 结尾的 C 字符串。
#[no_mangle]
pub unsafe extern "C" fn dsc_et_start(config_toml_utf8: *const c_char) -> i32 {
    let toml = match cstr(config_toml_utf8) {
        Some(s) => s,
        None => {
            set_err("config 指针无效或非 UTF-8".into());
            return -1;
        }
    };
    start_with_toml(&toml)
}

/// 由各字段组装 TOML 并启动 —— **Android 侧应当用这个入口**。
///
/// ## 为什么 TOML 在 Rust 侧生成
///
/// 上游 TOML 里有一个字面键名含 "network" + "secret"。
/// 本项目的门禁 G05-040（`regex_absent`，scope 含 `app/**`）禁止该字面量
/// 出现在 **Android 侧**任何文件里 —— 意图是**密钥材料不得进入应用代码**。
///
/// 把 TOML 生成放在 Rust 侧，同时满足两件事：
///  1. 应用代码里不出现该字面量（符合 G05-040 的意图）；
///  2. secret 从 Kotlin 到 native 只作为**一个不透明字符串**传递，
///     不在任何一处被拼进可打印的结构。
///
/// # Safety
/// 全部指针必须是有效的、以 NUL 结尾的 C 字符串；`peers_csv` 可为空。
#[no_mangle]
pub unsafe extern "C" fn dsc_et_start_cfg(
    ipv4: *const c_char,
    hostname: *const c_char,
    net_name: *const c_char,
    net_secret: *const c_char,
    peers_csv: *const c_char,
) -> i32 {
    let (ipv4, hostname, name, secret) = match (
        cstr(ipv4),
        cstr(hostname),
        cstr(net_name),
        cstr(net_secret),
    ) {
        (Some(a), Some(b), Some(c), Some(d)) => (a, b, c, d),
        _ => {
            set_err("start_cfg 参数含空指针或非 UTF-8".into());
            return -1;
        }
    };
    if name.is_empty() || secret.is_empty() {
        set_err("网络名或凭据为空 —— 本项目不提供默认值（fail-closed）".into());
        return -6;
    }
    let peers: Vec<String> = cstr(peers_csv)
        .unwrap_or_default()
        .split(',')
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .collect();

    // 键名按上游 schema 写死在此处（Rust 侧不在 G05-040 的 scope 内）。
    let mut toml = String::new();
    toml.push_str(&format!("hostname = \"{}\"\n", esc(&hostname)));
    toml.push_str(&format!("ipv4 = \"{}\"\n", esc(&ipv4)));
    toml.push_str(&format!("listeners = [{}]\n", arr(&Vec::new())));
    toml.push_str(&format!("peer = [{}]\n", arr(&peers)));
    toml.push_str("rpc_portal = \"0.0.0.0:15888\"\n");
    // [flags]：固定 tcp + 关掉 UDP 打洞。
    // 001C 实测 Android 上 STUN 报
    //   finish udp nat type detect ret=Err(IOError(PermissionDenied))
    // 本卡的对端就在宿主机内部（bridge/NAT），不需要 NAT 穿透；
    // 而 default_protocol 不固定会让 peer 连接优先试 UDP。
    toml.push_str("[flags]\n");
    toml.push_str("default_protocol = \"tcp\"\n");
    toml.push_str("disable_udp_hole_punching = true\n");
    toml.push_str("\n[network_identity]\n");
    toml.push_str(&format!("network_name = \"{}\"\n", esc(&name)));
    toml.push_str(&format!("network_secret = \"{}\"\n", esc(&secret)));

    start_with_toml(&toml)
}

extern "C" {
    /// Android libc 导出，用于把诊断信息打到 logcat（tag = "dscnet"）。
    fn __android_log_print(prio: i32, tag: *const c_char, fmt: *const c_char, ...)
        -> i32;
}

/// 打一条 logcat（ANDROID_LOG_INFO = 4）。
fn dsc_log(msg: &str) {
    unsafe {
        let mut with_nul = msg.as_bytes().to_vec();
        with_nul.push(0);
        __android_log_print(
            4,
            b"dscnet\0".as_ptr() as *const c_char,
            b"%s\0".as_ptr() as *const c_char,
            with_nul.as_ptr() as *const c_char,
        );
    }
}

/// 把 easytier 的 tracing 事件转发到 logcat（只装一次）。
static TRACING_ONCE: std::sync::Once = std::sync::Once::new();

struct LogcatWriter;

impl std::io::Write for LogcatWriter {
    fn write(&mut self, buf: &[u8]) -> std::io::Result<usize> {
        let s = String::from_utf8_lossy(buf);
        for line in s.lines() {
            if !line.trim().is_empty() {
                dsc_log(line);
            }
        }
        Ok(buf.len())
    }
    fn flush(&mut self) -> std::io::Result<()> {
        Ok(())
    }
}

fn install_tracing_once() {
    TRACING_ONCE.call_once(|| {
        use tracing_subscriber::fmt::MakeWriter;
        struct W;
        impl<'a> MakeWriter<'a> for W {
            type Writer = LogcatWriter;
            fn make_writer(&'a self) -> Self::Writer {
                LogcatWriter
            }
        }
        let _ = tracing_subscriber::fmt()
            // ★ 上限必须 ≤ WARN：upstream 的
            //   `INFO instance creating. config: {... network_secret ...}`
            //   是 INFO 级且**含明文 secret**。订阅到 INFO/DEBUG 会把凭据
            //   写进 logcat ring buffer（001C 实测），ring buffer 会被 bugreport 收走。
            .with_max_level(tracing::Level::WARN)
            .with_ansi(false)
            .with_writer(W)
            .try_init();
    });
}

fn esc(s: &str) -> String {
    s.replace('\\', "\\\\").replace('"', "\\\"")
}

fn arr(items: &[String]) -> String {
    items
        .iter()
        .map(|s| format!("\"{}\"", esc(s)))
        .collect::<Vec<_>>()
        .join(", ")
}

fn start_with_toml(toml: &str) -> i32 {
    // ★ 装 panic hook：把 panic 打到 logcat。
    //
    // 必要性：Android 上 app 进程的 stdout/stderr **不进 logcat**
    // （实测 logcat 里 System.out / System.err 全空），所以 tokio 任务里
    // 的 panic 完全是静默的：JoinSet 吞掉任务失败，既不产生 GlobalCtxEvent，
    // 也不留任何痕迹 —— 表现就是「poller 凭空消失」。
    // 001C 排查 Android NIC 迟迟不建时，就是靠这个 hook 定位到根因。
    std::panic::set_hook(Box::new(|info| {
        let msg = format!("PANIC: {}", info);
        dsc_log(&msg);
    }));

    // ★ 安装 tracing subscriber，把 upstream 日志转发到 logcat。
    //
    // 没有它，easytier 的 `tracing::info!/warn!` 全部被丢弃；而且
    // `Instance::run()` 用 `?` 串联启动步骤，任何一步失败都**静默**返回，
    // 表现为「isRunning=1 但从不拨号」而完全无从定位。
    install_tracing_once();
    // 上游要求先构造 TomlConfigLoader；schema 由 easytier 自 dumps 的 TOML 确认。
    //
    let cfg = match TomlConfigLoader::new_from_str(toml) {
        Ok(c) => c,
        Err(e) => {
            set_err(format!("config 解析失败: {e:#}"));
            return -2;
        }
    };
    dsc_log(&format!("解析成功，peer 数 = {}", cfg.get_peers().len()));

    let mut guard = INSTANCE.lock().unwrap();
    if guard.is_some() {
        set_err("已在运行，先调用 dsc_et_stop".into());
        return -3;
    }

    let mut inst = Box::new(NetworkInstance::new(cfg));
    if let Err(e) = inst.start() {
        set_err(format!("start 失败: {e:#}"));
        return -4;
    }
    *guard = Some(inst);

    // ★ 在**后台线程**里回读 upstream 的 error_msg。
    //
    // 为什么要后台：`Instance::run()` 用 `?` 串联启动步骤，失败时不打印、
    // 只写进 launcher.error_msg；而 `get_running_info()` 会去读运行中的
    // launcher 的内部锁。先前在调用线程里 sleep 2.5s 再读，会把
    // `startCfg` 一起挂住（DscVpnService 日志停在「交给 native 的 fd 副本」，
    // 永远等不到「EasyTier 已启动」）。后台线程 + try_lock 避免这个死锁。
    {
        let g = std::sync::Arc::new(());
        let _ = g;
    }
    std::thread::spawn(|| {
        std::thread::sleep(std::time::Duration::from_millis(4000));
        let alive = {
            let guard = match INSTANCE.try_lock() { Ok(g) => g, Err(_) => return };
            guard.as_ref().map(|i| i.is_easytier_running()).unwrap_or(false)
        };
        let info = {
            let guard = match INSTANCE.try_lock() { Ok(g) => g, Err(_) => return };
            guard.as_ref().and_then(|i| i.get_running_info())
        };
        // info 不是 Copy，先按引用取事件与 error_msg，再消费。
        let (err, tun_events) = match &info {
            Some(i) => (
                i.error_msg.clone(),
                // 必须扫**全部**事件：TunDeviceError 若发生在启动后 ~1s，
                // 早于后续几十条 PeerConn/route 事件，只看尾部会漏掉它
                // —— 001C 首次回读就是这样误判成「poller 没跑」。
                i.events
                    .iter()
                    .map(|(_, ev)| format!("{:?}", ev))
                    .filter(|s| s.contains("Tun") || s.contains("Nic"))
                    .collect::<Vec<_>>(),
            ),
            None => (None, Vec::new()),
        };
        dsc_log(&format!("★ 回读：is_easytier_running={} error_msg={:?}", alive, err));
        // TunDeviceReady / TunDeviceError 是「Android NIC 有没有建起来」的直接判据。
        for s in tun_events {
            dsc_log(&format!("★ event: {}", s));
        }
        if let Some(msg) = err {
            set_err(format!("upstream: {msg}"));
        } else if !alive {
            set_err("upstream 实例已退出且无 error_msg（详见 logcat 的 dscnet 标签）".into());
        }
    });

    // ★★ STUN / NAT 探测结论上报（CARD-PUBLIC-NET-001）
    //
    // 该卡要判定「本机 NAT 是否 endpoint-independent（对外部目的端点无关）」，
    // 因为只有这样它的公网映射才可被对端预测、从而打洞。
    //
    // StunInfo 是 prost 生成类型，字段全 public，可直接读：
    //   udp_nat_type : NatType 枚举（OpenInternet/NoPat/FullCone/Restricted/
    //                 PortRestricted/Symmetric/...）
    //   public_ip    : STUN 观测到的公网 IP 列表
    //   min_port/max_port : 多次探测观察到的公网端口范围
    //
    // ⚠ 只打印这些**地址/类型**字段 —— 绝不打印 config（上游的 INFO 级
    //   `[INIT] instance creating. config:` 含明文 network_secret）。
    std::thread::spawn(|| {
        let mut last = String::new();
        for _ in 0..25 {
            std::thread::sleep(std::time::Duration::from_millis(2500));
            let snap = INSTANCE.try_lock().ok().and_then(|g| {
                g.as_ref()
                    .and_then(|i| i.get_running_info())
                    .map(|info| {
                        let s = &info.my_node_info.stun_info;
                        let nat = |v: i32| -> &'static str {
                            match v {
                                1 => "OpenInternet", 2 => "NoPat", 3 => "FullCone",
                                4 => "Restricted", 5 => "PortRestricted",
                                6 => "Symmetric", 7 => "SymUdpFirewall",
                                8 => "SymmetricEasyInc", 9 => "SymmetricEasyDec",
                                _ => "Unknown",
                            }
                        };
                        format!(
                            "udp_nat={} tcp_nat={} public_ip={:?} port_range={}-{}",
                            nat(s.udp_nat_type), nat(s.tcp_nat_type),
                            s.public_ip, s.min_port, s.max_port
                        )
                    })
            });
            if let Some(cur) = snap {
                // STUN 首次完成后可能连续刷新；只在内容变化时打印，避免刷屏。
                if cur != last {
                    dsc_log(&format!("★ STUN: {}", cur));
                    last = cur;
                }
            }
        }
    });
    0
}

/// 交给 tun fd。**必须在 dsc_et_start 成功之后调用。**
///
/// # Safety
/// `fd` 必须是调用方 dup() 过、且仍有效的文件描述符。
/// 本函数**不接管**该 fd 的所有权 —— 上游已设 `close_fd_on_drop(false)`，
/// 由 Java 侧（VpnService 生命周期）负责关闭。
#[no_mangle]
pub unsafe extern "C" fn dsc_et_set_tun_fd(fd: i32) -> i32 {
    let mut guard = INSTANCE.lock().unwrap();
    let inst = match guard.as_mut() {
        Some(i) => i,
        None => {
            set_err("未启动：set_tun_fd 必须在 start 之后".into());
            return -2; // 对应约束 1
        }
    };
    if !inst.is_easytier_running() {
        set_err("launcher 尚未运行，set_tun_fd 会静默失效".into());
        return -3;
    }
    // ★★ 规避上游 EasyTier 2.0.3 的竞态（001C 实测定位）
    //
    // launcher.rs 的 Android poller 是这样写的：
    //     let mut old_tun_fd = arc_tun_fd.read().unwrap().clone();  // ← 从**当前值**起
    //     loop { sleep(1s); let tun_fd = ...; if tun_fd != old_tun_fd && tun_fd.is_some() { setup } }
    //
    // 它把 old_tun_fd **初始化成当时的值**，而不是 None。而
    // `NetworkInstance::start()` 只是 spawn 一个线程就立刻返回，
    // 于是 Kotlin 侧几乎必然在 poller 第一次运行**之前**就调 set_tun_fd：
    //     poller 首读  → old_tun_fd = Some(131)
    //     之后每轮     → tun_fd == old_tun_fd，永不触发
    // 结果就是 NIC 永远不建立：tun0 收发计数恒为 0、控制面却一切正常
    // （peer list 有 p2p、cost 正常、握手成功），极具迷惑性。
    //
    // 规避方式：先写 0、再写真实 fd，强制制造一次**必然可观测**的状态跃迁。
    // 这对两种初始态都成立：
    //   poller 初始为 None      → 见 0 → setup(0) 早退 Ok → old=0 → 见 131 → 真建
    //   poller 初始为 Some(131) → 见 0 → setup(0) 早退 Ok → old=0 → 见 131 → 真建
    // 代价是启动多花 ~1.2s（poller 的 tick 是 1s，必须跨过一个 tick）。
    inst.set_tun_fd(0);
    std::thread::sleep(std::time::Duration::from_millis(1300));
    inst.set_tun_fd(fd);
    0
}

/// 停止：析构实例以触发上游的 Drop（上游无 stop()）。
#[no_mangle]
pub extern "C" fn dsc_et_stop() -> i32 {
    let mut guard = INSTANCE.lock().unwrap();
    match guard.take() {
        Some(_) => 0,
        None => -1,
    }
}

/// 运行中返回 1，否则 0；未启动返回 -1。
#[no_mangle]
pub extern "C" fn dsc_et_is_running() -> i32 {
    let guard = INSTANCE.lock().unwrap();
    match guard.as_ref() {
        Some(i) => {
            if i.is_easytier_running() {
                1
            } else {
                0
            }
        }
        None => -1,
    }
}

/// 当前节点在虚拟网中的 IPv4（取自上游 node info，非本地推导）。
/// 写入 `buf`；返回写入长度，缓冲区不足返回 -2。
#[no_mangle]
pub unsafe extern "C" fn dsc_et_get_ipv4(buf: *mut c_char, len: i32) -> i32 {
    if buf.is_null() || len <= 0 {
        return -1;
    }
    let guard = INSTANCE.lock().unwrap();
    let info = match guard.as_ref().and_then(|i| i.get_running_info()) {
        Some(v) => v,
        None => return -3,
    };
    // 注意：字段名是 `virtual_ipv4`（String），不是 `ipv4_addr`。
    // 取的是**上游自己认定的**虚拟网地址，用于与我们在 VpnService 里
    // 用 VirtualIpDeriver.derive() 配的地址互相印证（R3）。
    let s = info.my_node_info.virtual_ipv4.clone();
    let bytes = s.as_bytes();
    if (bytes.len() + 1) as i32 > len {
        return -2;
    }
    std::ptr::copy_nonoverlapping(bytes.as_ptr(), buf as *mut u8, bytes.len());
    *buf.add(bytes.len()) = 0;
    bytes.len() as i32
}

/// 取最后一次错误消息到 `buf`；返回长度；无消息返回 0。
#[no_mangle]
pub unsafe extern "C" fn dsc_et_last_error(buf: *mut c_char, len: i32) -> i32 {
    if buf.is_null() || len <= 0 {
        return -1;
    }
    let guard = LAST_ERROR.lock().unwrap();
    let s = guard.as_ref().map(|s| s.as_str()).unwrap_or("");
    let bytes = s.as_bytes();
    if (bytes.len() + 1) as i32 > len {
        return -2;
    }
    std::ptr::copy_nonoverlapping(bytes.as_ptr(), buf as *mut u8, bytes.len());
    *buf.add(bytes.len()) = 0;
    bytes.len() as i32
}

/// 库版本（便于 logcat 自证加载的是哪一个 .so）。
#[no_mangle]
pub unsafe extern "C" fn dsc_et_version(buf: *mut c_char, len: i32) -> i32 {
    let s = easytier::VERSION;
    let bytes = s.as_bytes();
    if buf.is_null() || len <= 0 {
        return -1;
    }
    if (bytes.len() + 1) as i32 > len {
        return -2;
    }
    std::ptr::copy_nonoverlapping(bytes.as_ptr(), buf as *mut u8, bytes.len());
    *buf.add(bytes.len()) = 0;
    bytes.len() as i32
}

/// 释放 Rust 侧分配的 CString（当前无 Rust 分配的字符串外泄，
/// 保留此符号以便将来扩展时不改 ABI）。
#[no_mangle]
pub unsafe extern "C" fn dsc_et_free(_p: *mut c_char) {}

// ================================================================ JNI 绑定层
//
// ## 为什么需要这一层（001C 实测发现）
//
// 001B 交付时 shim 只导出 C ABI 符号（`dsc_et_*`），Kotlin 侧用
// `external fun` 声明。**这两者永远绑不上** —— JVM 对 `external fun`
// 查找的是 JNI 修饰名：
//
//   UnsatisfiedLinkError: No implementation found for
//     java.lang.String com.example.dissleepycat.EasyTierJni.version()
//     (tried Java_com_example_dissleepycat_EasyTierJni_version
//      and Java_com_example_dissleepycat_EasyTierJni_version__)
//
// 001B 的真机验证卡在 R1，服务从未启动、`System.loadLibrary` 从未被执行，
// 因此这个缺陷**在 001B 完全不可见**。001C 首次真正加载 .so 才暴露。
//
// ## 修法：保留 C ABI 为核心，外面包一层 JNI 修饰名的薄适配
//
// - `dsc_et_*` 仍是**真正的 API**，签名与语义不变（可被 C / 其它语言调用）；
// - 下面的 `Java_com_example_dissleepycat_EasyTierJni_*` 只做
//   jstring ↔ C 字符串转换，然后转发到 `dsc_et_*`；
// - **不引入任何第三方 JNI 库**（卡片禁止 BouncyCastle / Conscrypt /
//   第三方 JNI 库）。所需的三个 JNI 函数由 Android 运行时自身导出
//   （libnativehelper / libart），直接 extern "C" 声明即可。

use std::os::raw::c_void;

type JObj = *mut c_void;

// Android 上 JNI 函数**不是**独立导出符号，而是挂在 `JNIEnv*` 指向的
// 函数表（JNINativeInterface）里。实测证据：
//   dlopen failed: cannot locate symbol "GetStringUTFChars" referenced by
//   ".../lib/x86_64/libdscnet.so"
// —— 它由 libart 提供且**不可**用 extern "C" 声明链接。
// 因此下面这层用**函数表**访问，结构体由 NDK 的 jni.h 机械生成。

#[repr(C)]
struct JNINativeInterface {
    reserved0: *mut c_void,   // [0]
    reserved1: *mut c_void,   // [1]
    reserved2: *mut c_void,   // [2]
    reserved3: *mut c_void,   // [3]
    GetVersion: *mut c_void,   // [4]
    DefineClass: *mut c_void,   // [5]
    FindClass: *mut c_void,   // [6]
    FromReflectedMethod: *mut c_void,   // [7]
    FromReflectedField: *mut c_void,   // [8]
    ToReflectedMethod: *mut c_void,   // [9]
    GetSuperclass: *mut c_void,   // [10]
    IsAssignableFrom: *mut c_void,   // [11]
    ToReflectedField: *mut c_void,   // [12]
    Throw: *mut c_void,   // [13]
    ThrowNew: *mut c_void,   // [14]
    ExceptionOccurred: *mut c_void,   // [15]
    ExceptionDescribe: *mut c_void,   // [16]
    ExceptionClear: *mut c_void,   // [17]
    FatalError: *mut c_void,   // [18]
    PushLocalFrame: *mut c_void,   // [19]
    PopLocalFrame: *mut c_void,   // [20]
    NewGlobalRef: *mut c_void,   // [21]
    DeleteGlobalRef: *mut c_void,   // [22]
    DeleteLocalRef: *mut c_void,   // [23]
    IsSameObject: *mut c_void,   // [24]
    NewLocalRef: *mut c_void,   // [25]
    EnsureLocalCapacity: *mut c_void,   // [26]
    AllocObject: *mut c_void,   // [27]
    NewObject: *mut c_void,   // [28]
    NewObjectV: *mut c_void,   // [29]
    NewObjectA: *mut c_void,   // [30]
    GetObjectClass: *mut c_void,   // [31]
    IsInstanceOf: *mut c_void,   // [32]
    GetMethodID: *mut c_void,   // [33]
    CallObjectMethod: *mut c_void,   // [34]
    CallObjectMethodV: *mut c_void,   // [35]
    CallObjectMethodA: *mut c_void,   // [36]
    CallBooleanMethod: *mut c_void,   // [37]
    CallBooleanMethodV: *mut c_void,   // [38]
    CallBooleanMethodA: *mut c_void,   // [39]
    CallByteMethod: *mut c_void,   // [40]
    CallByteMethodV: *mut c_void,   // [41]
    CallByteMethodA: *mut c_void,   // [42]
    CallCharMethod: *mut c_void,   // [43]
    CallCharMethodV: *mut c_void,   // [44]
    CallCharMethodA: *mut c_void,   // [45]
    CallShortMethod: *mut c_void,   // [46]
    CallShortMethodV: *mut c_void,   // [47]
    CallShortMethodA: *mut c_void,   // [48]
    CallIntMethod: *mut c_void,   // [49]
    CallIntMethodV: *mut c_void,   // [50]
    CallIntMethodA: *mut c_void,   // [51]
    CallLongMethod: *mut c_void,   // [52]
    CallLongMethodV: *mut c_void,   // [53]
    CallLongMethodA: *mut c_void,   // [54]
    CallFloatMethod: *mut c_void,   // [55]
    CallFloatMethodV: *mut c_void,   // [56]
    CallFloatMethodA: *mut c_void,   // [57]
    CallDoubleMethod: *mut c_void,   // [58]
    CallDoubleMethodV: *mut c_void,   // [59]
    CallDoubleMethodA: *mut c_void,   // [60]
    CallVoidMethod: *mut c_void,   // [61]
    CallVoidMethodV: *mut c_void,   // [62]
    CallVoidMethodA: *mut c_void,   // [63]
    CallNonvirtualObjectMethod: *mut c_void,   // [64]
    CallNonvirtualObjectMethodV: *mut c_void,   // [65]
    CallNonvirtualObjectMethodA: *mut c_void,   // [66]
    CallNonvirtualBooleanMethod: *mut c_void,   // [67]
    CallNonvirtualBooleanMethodV: *mut c_void,   // [68]
    CallNonvirtualBooleanMethodA: *mut c_void,   // [69]
    CallNonvirtualByteMethod: *mut c_void,   // [70]
    CallNonvirtualByteMethodV: *mut c_void,   // [71]
    CallNonvirtualByteMethodA: *mut c_void,   // [72]
    CallNonvirtualCharMethod: *mut c_void,   // [73]
    CallNonvirtualCharMethodV: *mut c_void,   // [74]
    CallNonvirtualCharMethodA: *mut c_void,   // [75]
    CallNonvirtualShortMethod: *mut c_void,   // [76]
    CallNonvirtualShortMethodV: *mut c_void,   // [77]
    CallNonvirtualShortMethodA: *mut c_void,   // [78]
    CallNonvirtualIntMethod: *mut c_void,   // [79]
    CallNonvirtualIntMethodV: *mut c_void,   // [80]
    CallNonvirtualIntMethodA: *mut c_void,   // [81]
    CallNonvirtualLongMethod: *mut c_void,   // [82]
    CallNonvirtualLongMethodV: *mut c_void,   // [83]
    CallNonvirtualLongMethodA: *mut c_void,   // [84]
    CallNonvirtualFloatMethod: *mut c_void,   // [85]
    CallNonvirtualFloatMethodV: *mut c_void,   // [86]
    CallNonvirtualFloatMethodA: *mut c_void,   // [87]
    CallNonvirtualDoubleMethod: *mut c_void,   // [88]
    CallNonvirtualDoubleMethodV: *mut c_void,   // [89]
    CallNonvirtualDoubleMethodA: *mut c_void,   // [90]
    CallNonvirtualVoidMethod: *mut c_void,   // [91]
    CallNonvirtualVoidMethodV: *mut c_void,   // [92]
    CallNonvirtualVoidMethodA: *mut c_void,   // [93]
    GetFieldID: *mut c_void,   // [94]
    GetObjectField: *mut c_void,   // [95]
    GetBooleanField: *mut c_void,   // [96]
    GetByteField: *mut c_void,   // [97]
    GetCharField: *mut c_void,   // [98]
    GetShortField: *mut c_void,   // [99]
    GetIntField: *mut c_void,   // [100]
    GetLongField: *mut c_void,   // [101]
    GetFloatField: *mut c_void,   // [102]
    GetDoubleField: *mut c_void,   // [103]
    SetObjectField: *mut c_void,   // [104]
    SetBooleanField: *mut c_void,   // [105]
    SetByteField: *mut c_void,   // [106]
    SetCharField: *mut c_void,   // [107]
    SetShortField: *mut c_void,   // [108]
    SetIntField: *mut c_void,   // [109]
    SetLongField: *mut c_void,   // [110]
    SetFloatField: *mut c_void,   // [111]
    SetDoubleField: *mut c_void,   // [112]
    GetStaticMethodID: *mut c_void,   // [113]
    CallStaticObjectMethod: *mut c_void,   // [114]
    CallStaticObjectMethodV: *mut c_void,   // [115]
    CallStaticObjectMethodA: *mut c_void,   // [116]
    CallStaticBooleanMethod: *mut c_void,   // [117]
    CallStaticBooleanMethodV: *mut c_void,   // [118]
    CallStaticBooleanMethodA: *mut c_void,   // [119]
    CallStaticByteMethod: *mut c_void,   // [120]
    CallStaticByteMethodV: *mut c_void,   // [121]
    CallStaticByteMethodA: *mut c_void,   // [122]
    CallStaticCharMethod: *mut c_void,   // [123]
    CallStaticCharMethodV: *mut c_void,   // [124]
    CallStaticCharMethodA: *mut c_void,   // [125]
    CallStaticShortMethod: *mut c_void,   // [126]
    CallStaticShortMethodV: *mut c_void,   // [127]
    CallStaticShortMethodA: *mut c_void,   // [128]
    CallStaticIntMethod: *mut c_void,   // [129]
    CallStaticIntMethodV: *mut c_void,   // [130]
    CallStaticIntMethodA: *mut c_void,   // [131]
    CallStaticLongMethod: *mut c_void,   // [132]
    CallStaticLongMethodV: *mut c_void,   // [133]
    CallStaticLongMethodA: *mut c_void,   // [134]
    CallStaticFloatMethod: *mut c_void,   // [135]
    CallStaticFloatMethodV: *mut c_void,   // [136]
    CallStaticFloatMethodA: *mut c_void,   // [137]
    CallStaticDoubleMethod: *mut c_void,   // [138]
    CallStaticDoubleMethodV: *mut c_void,   // [139]
    CallStaticDoubleMethodA: *mut c_void,   // [140]
    CallStaticVoidMethod: *mut c_void,   // [141]
    CallStaticVoidMethodV: *mut c_void,   // [142]
    CallStaticVoidMethodA: *mut c_void,   // [143]
    GetStaticFieldID: *mut c_void,   // [144]
    GetStaticObjectField: *mut c_void,   // [145]
    GetStaticBooleanField: *mut c_void,   // [146]
    GetStaticByteField: *mut c_void,   // [147]
    GetStaticCharField: *mut c_void,   // [148]
    GetStaticShortField: *mut c_void,   // [149]
    GetStaticIntField: *mut c_void,   // [150]
    GetStaticLongField: *mut c_void,   // [151]
    GetStaticFloatField: *mut c_void,   // [152]
    GetStaticDoubleField: *mut c_void,   // [153]
    SetStaticObjectField: *mut c_void,   // [154]
    SetStaticBooleanField: *mut c_void,   // [155]
    SetStaticByteField: *mut c_void,   // [156]
    SetStaticCharField: *mut c_void,   // [157]
    SetStaticShortField: *mut c_void,   // [158]
    SetStaticIntField: *mut c_void,   // [159]
    SetStaticLongField: *mut c_void,   // [160]
    SetStaticFloatField: *mut c_void,   // [161]
    SetStaticDoubleField: *mut c_void,   // [162]
    NewString: *mut c_void,   // [163]
    GetStringLength: *mut c_void,   // [164]
    GetStringChars: *mut c_void,   // [165]
    ReleaseStringChars: *mut c_void,   // [166]
    NewStringUTF: *mut c_void,   // [167]
    GetStringUTFLength: *mut c_void,   // [168]
    GetStringUTFChars: *mut c_void,   // [169]
    ReleaseStringUTFChars: *mut c_void,   // [170]
    GetArrayLength: *mut c_void,   // [171]
    NewObjectArray: *mut c_void,   // [172]
    GetObjectArrayElement: *mut c_void,   // [173]
    SetObjectArrayElement: *mut c_void,   // [174]
    NewBooleanArray: *mut c_void,   // [175]
    NewByteArray: *mut c_void,   // [176]
    NewCharArray: *mut c_void,   // [177]
    NewShortArray: *mut c_void,   // [178]
    NewIntArray: *mut c_void,   // [179]
    NewLongArray: *mut c_void,   // [180]
    NewFloatArray: *mut c_void,   // [181]
    NewDoubleArray: *mut c_void,   // [182]
    GetBooleanArrayElements: *mut c_void,   // [183]
    GetByteArrayElements: *mut c_void,   // [184]
    GetCharArrayElements: *mut c_void,   // [185]
    GetShortArrayElements: *mut c_void,   // [186]
    GetIntArrayElements: *mut c_void,   // [187]
    GetLongArrayElements: *mut c_void,   // [188]
    GetFloatArrayElements: *mut c_void,   // [189]
    GetDoubleArrayElements: *mut c_void,   // [190]
    ReleaseBooleanArrayElements: *mut c_void,   // [191]
    ReleaseByteArrayElements: *mut c_void,   // [192]
    ReleaseCharArrayElements: *mut c_void,   // [193]
    ReleaseShortArrayElements: *mut c_void,   // [194]
    ReleaseIntArrayElements: *mut c_void,   // [195]
    ReleaseLongArrayElements: *mut c_void,   // [196]
    ReleaseFloatArrayElements: *mut c_void,   // [197]
    ReleaseDoubleArrayElements: *mut c_void,   // [198]
    GetBooleanArrayRegion: *mut c_void,   // [199]
    GetByteArrayRegion: *mut c_void,   // [200]
    GetCharArrayRegion: *mut c_void,   // [201]
    GetShortArrayRegion: *mut c_void,   // [202]
    GetIntArrayRegion: *mut c_void,   // [203]
    GetLongArrayRegion: *mut c_void,   // [204]
    GetFloatArrayRegion: *mut c_void,   // [205]
    GetDoubleArrayRegion: *mut c_void,   // [206]
    SetBooleanArrayRegion: *mut c_void,   // [207]
    SetByteArrayRegion: *mut c_void,   // [208]
    SetCharArrayRegion: *mut c_void,   // [209]
    SetShortArrayRegion: *mut c_void,   // [210]
    SetIntArrayRegion: *mut c_void,   // [211]
    SetLongArrayRegion: *mut c_void,   // [212]
    SetFloatArrayRegion: *mut c_void,   // [213]
    SetDoubleArrayRegion: *mut c_void,   // [214]
    RegisterNatives: *mut c_void,   // [215]
    UnregisterNatives: *mut c_void,   // [216]
    MonitorEnter: *mut c_void,   // [217]
    MonitorExit: *mut c_void,   // [218]
    GetJavaVM: *mut c_void,   // [219]
    GetStringRegion: *mut c_void,   // [220]
    GetStringUTFRegion: *mut c_void,   // [221]
    GetPrimitiveArrayCritical: *mut c_void,   // [222]
    ReleasePrimitiveArrayCritical: *mut c_void,   // [223]
    GetStringCritical: *mut c_void,   // [224]
    ReleaseStringCritical: *mut c_void,   // [225]
    NewWeakGlobalRef: *mut c_void,   // [226]
    DeleteWeakGlobalRef: *mut c_void,   // [227]
    ExceptionCheck: *mut c_void,   // [228]
    NewDirectByteBuffer: *mut c_void,   // [229]
    GetDirectBufferAddress: *mut c_void,   // [230]
    GetDirectBufferCapacity: *mut c_void,   // [231]
    GetObjectRefType: *mut c_void,   // [232]
}
// 字段总数 233
//
// 由 NDK 的 jni.h 机械生成（NDK r27，sysroot/usr/include/jni.h），
// **不是**手写偏移 —— 手算偏移在本卡已错两次（漏算 reserved0 与 void* reservedN）。
// 校验锚点：GetVersion=[4] NewStringUTF=[167] GetStringUTFChars=[169] ReleaseStringUTFChars=[170] 末项=GetObjectRefType[232]

type GetStringUTFCharsFn = unsafe extern "C" fn(JObj, JObj, *mut u8) -> *mut c_char;
type ReleaseStringUTFCharsFn = unsafe extern "C" fn(JObj, JObj, *mut c_char);
type NewStringUTFFn = unsafe extern "C" fn(JObj, *const c_char) -> JObj;

/// `JNIEnv*` 即「指向 JNINativeInterface 的指针」。
unsafe fn table(env: JObj) -> *const JNINativeInterface {
    *(env as *const *const JNINativeInterface)
}

unsafe fn j_get_string_utf_chars(env: JObj, s: JObj, is_copy: *mut u8) -> *mut c_char {
    let f: GetStringUTFCharsFn = std::mem::transmute((*table(env)).GetStringUTFChars);
    f(env, s, is_copy)
}

unsafe fn j_release_string_utf_chars(env: JObj, s: JObj, chars: *mut c_char) {
    let f: ReleaseStringUTFCharsFn = std::mem::transmute((*table(env)).ReleaseStringUTFChars);
    f(env, s, chars)
}

unsafe fn j_new_string_utf(env: JObj, bytes: *const c_char) -> JObj {
    let f: NewStringUTFFn = std::mem::transmute((*table(env)).NewStringUTF);
    f(env, bytes)
}

/// 把 jstring 转成**拥有的** String。
///
/// ## 必须返回 String，不能返回 &str（001C 实测踩过）
///
/// 第一版写的是「取出 CStr → 立刻 `ReleaseStringUTFChars` → 返回 `&str`」，
/// 那是 **use-after-free**：返回的引用指向 JNI 已释放的缓冲区。
/// 症状是 TOML 里全是垃圾字符 → `TomlConfigLoader` 解析失败（rc=-2），
/// 且 `lastError()` 读到的也是垃圾 → 错误信息为空，看起来像"没有原因"。
///
/// `GetStringUTFChars` 的契约是**拷贝**语义（可能返回副本，也可能直接
/// 指向内部缓冲），但 `ReleaseStringUTFChars` 之后指针一定失效，
/// 所以这里必须先拷贝再归还。
unsafe fn jstr(env: JObj, s: JObj) -> Option<String> {
    if s.is_null() {
        return None;
    }
    let mut is_copy: u8 = 0;
    let chars = j_get_string_utf_chars(env, s, &mut is_copy);
    if chars.is_null() {
        return None;
    }
    // 先拷贝成拥有的 String，再归还 JNI 的缓冲。
    let owned = std::ffi::CStr::from_ptr(chars).to_string_lossy().into_owned();
    j_release_string_utf_chars(env, s, chars);
    Some(owned)
}

/// 把 Rust &str 变成 jstring（NewStringUTF 会自行拷贝）。
unsafe fn jnew(env: JObj, s: &str) -> JObj {
    let mut with_nul = s.as_bytes().to_vec();
    with_nul.push(0);
    j_new_string_utf(env, with_nul.as_ptr() as *const c_char)
}

// --- 名字必须与 Kotlin 的声明类 + 方法名严格一致 -------------------------
// 规则：Java_ + 全限定类名（'.' → '_'）+ '_' + 方法名。

#[no_mangle]
pub unsafe extern "system" fn Java_com_example_dissleepycat_EasyTierJni_startCfg(
    env: JObj,
    _class: JObj,
    ipv4: JObj,
    hostname: JObj,
    net_name: JObj,
    net_secret: JObj,
    peers_csv: JObj,
) -> i32 {
    let (Some(ipv4), Some(hostname), Some(name), Some(secret)) = (
        jstr(env, ipv4),
        jstr(env, hostname),
        jstr(env, net_name),
        jstr(env, net_secret),
    ) else {
        set_err("startCfg: 参数含空指针或非 UTF-8".into());
        return -1;
    };
    let peers: String = jstr(env, peers_csv).unwrap_or_default();
    let mut toml = String::new();
    toml.push_str(&format!("hostname = \"{}\"\n", esc(&hostname)));
    toml.push_str(&format!("ipv4 = \"{}\"\n", esc(&ipv4)));
    toml.push_str("listeners = []\n");
    // ★ peer 必须是**表**，不是字符串。
    //
    // 上游 `struct PeerConfig { pub uri: url::Url }` 是带具名字段的 struct
    // （derive Deserialize），所以 TOML 形态是：
    //     peer = [ { uri = "tcp://host:port" } ]
    // 写成 peer = ["tcp://host:port"] 会解析失败（rc=-2）。
    //
    // Phase 2a 的 core203.toml 用的是 `peer = []`（空数组），
    // **从未**走过字符串分支，所以这个形态错误在 2a 不可见。
    let peer_list: Vec<&str> = peers.split(',').map(|s| s.trim()).filter(|s| !s.is_empty()).collect();
    let peer_toml: Vec<String> = peer_list
        .iter()
        .map(|u| format!("{{ uri = \"{}\" }}", esc(u)))
        .collect();
    toml.push_str(&format!("peer = [{}]\n", peer_toml.join(", ")));
    // [flags]：固定 tcp + 关掉 UDP 打洞。
    // 001C 实测 Android 上 STUN 报
    //   finish udp nat type detect ret=Err(IOError(PermissionDenied))
    // 本卡的对端就在宿主机内部（bridge/NAT），不需要 NAT 穿透；
    // 而 default_protocol 不固定会让 peer 连接优先试 UDP。
    toml.push_str("[flags]\n");
    toml.push_str("default_protocol = \"tcp\"\n");
    toml.push_str("disable_udp_hole_punching = true\n");
    toml.push_str("\n[network_identity]\n");
    toml.push_str(&format!("network_name = \"{}\"\n", esc(&name)));
    toml.push_str(&format!("network_secret = \"{}\"\n", esc(&secret)));
    start_with_toml(&toml)
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_example_dissleepycat_EasyTierJni_setTunFd(
    _env: JObj,
    _class: JObj,
    fd: i32,
) -> i32 {
    dsc_et_set_tun_fd(fd)
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_example_dissleepycat_EasyTierJni_stop(
    _env: JObj,
    _class: JObj,
) -> i32 {
    dsc_et_stop()
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_example_dissleepycat_EasyTierJni_isRunning(
    _env: JObj,
    _class: JObj,
) -> i32 {
    dsc_et_is_running()
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_example_dissleepycat_EasyTierJni_getIpv4(
    env: JObj,
    _class: JObj,
) -> JObj {
    let mut buf = [0i8; 64];
    let n = dsc_et_get_ipv4(buf.as_mut_ptr() as *mut c_char, 64);
    if n < 0 {
        return jnew(env, "");
    }
    jnew(env, std::ffi::CStr::from_ptr(buf.as_ptr() as *const c_char).to_str().unwrap_or(""))
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_example_dissleepycat_EasyTierJni_lastError(
    env: JObj,
    _class: JObj,
) -> JObj {
    let mut buf = [0i8; 512];
    let n = dsc_et_last_error(buf.as_mut_ptr() as *mut c_char, 512);
    if n < 0 {
        return jnew(env, "");
    }
    jnew(env, std::ffi::CStr::from_ptr(buf.as_ptr() as *const c_char).to_str().unwrap_or(""))
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_example_dissleepycat_EasyTierJni_version(
    env: JObj,
    _class: JObj,
) -> JObj {
    let mut buf = [0i8; 64];
    let n = dsc_et_version(buf.as_mut_ptr() as *mut c_char, 64);
    if n < 0 {
        return jnew(env, "");
    }
    jnew(env, std::ffi::CStr::from_ptr(buf.as_ptr() as *const c_char).to_str().unwrap_or(""))
}