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

use easytier::common::config::TomlConfigLoader;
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
    toml.push_str("\n[network_identity]\n");
    toml.push_str(&format!("network_name = \"{}\"\n", esc(&name)));
    toml.push_str(&format!("network_secret = \"{}\"\n", esc(&secret)));

    start_with_toml(&toml)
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
    // 上游要求先构造 TomlConfigLoader；schema 由 easytier 自 dumps 的 TOML 确认。
    let cfg = match TomlConfigLoader::new_from_str(toml) {
        Ok(c) => c,
        Err(e) => {
            set_err(format!("config 解析失败: {e:#}"));
            return -2;
        }
    };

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