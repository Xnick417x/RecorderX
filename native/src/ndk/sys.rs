//! Low-level Android Bionic runtime primitives (`dlopen`, `dlsym`, `clock_gettime`, `dup`/`close`, logcat).

use std::ffi::{c_char, c_int, c_void, CStr, CString};
use std::sync::OnceLock;

#[cfg(target_pointer_width = "64")]
const RTLD_NOW: c_int = 0x2;
#[cfg(target_pointer_width = "32")]
const RTLD_NOW: c_int = 0x0;

const CLOCK_MONOTONIC: c_int = 1;

#[repr(C)]
struct Timespec {
    tv_sec: isize,
    tv_nsec: isize,
}

extern "C" {
    fn dlopen(filename: *const c_char, flags: c_int) -> *mut c_void;
    fn dlsym(handle: *mut c_void, symbol: *const c_char) -> *mut c_void;
    fn dlerror() -> *const c_char;
    fn clock_gettime(clk_id: c_int, tp: *mut Timespec) -> c_int;
    fn dup(oldfd: c_int) -> c_int;
    fn close(fd: c_int) -> c_int;
}

/// Handle to a dynamically loaded Android NDK shared library (`libmediandk.so`, `libaaudio.so`, etc.).
/// Intentionally kept open for process lifetime inside `OnceLock`.
pub struct DynLib {
    handle: *mut c_void,
    name: &'static str,
}

// SAFETY: `dlopen` handles are process-global immutable pointers safe to share across threads.
unsafe impl Send for DynLib {}
unsafe impl Sync for DynLib {}

impl DynLib {
    pub fn open(name: &'static str) -> Result<Self, String> {
        let cname = CString::new(name).map_err(|_| format!("invalid lib name: {name}"))?;
        let handle = unsafe { dlopen(cname.as_ptr(), RTLD_NOW) };
        if handle.is_null() {
            let err = unsafe {
                let p = dlerror();
                if p.is_null() {
                    "unknown dlopen error".to_string()
                } else {
                    CStr::from_ptr(p).to_string_lossy().into_owned()
                }
            };
            return Err(format!("dlopen({name}) failed: {err}"));
        }
        Ok(Self { handle, name })
    }

    /// Looks up a required C symbol and casts it to function pointer type `T`.
    ///
    /// # Safety
    /// Caller must specify the exact C ABI function signature in `T`.
    pub unsafe fn sym<T: Copy>(&self, sym_name: &str) -> Result<T, String> {
        let cname = CString::new(sym_name).map_err(|_| format!("invalid symbol: {sym_name}"))?;
        let ptr = dlsym(self.handle, cname.as_ptr());
        if ptr.is_null() {
            return Err(format!("missing symbol {sym_name} in {}", self.name));
        }
        Ok(std::mem::transmute_copy::<*mut c_void, T>(&ptr))
    }

    /// Looks up an optional C symbol (returns `None` on older API levels).
    ///
    /// # Safety
    /// Caller must specify the exact C ABI function signature in `T`.
    pub unsafe fn opt_sym<T: Copy>(&self, sym_name: &str) -> Option<T> {
        let cname = CString::new(sym_name).ok()?;
        let ptr = dlsym(self.handle, cname.as_ptr());
        if ptr.is_null() {
            None
        } else {
            Some(std::mem::transmute_copy::<*mut c_void, T>(&ptr))
        }
    }
}

/// Returns `CLOCK_MONOTONIC` timestamp in microseconds.
#[inline]
pub fn monotonic_time_us() -> i64 {
    let mut ts = Timespec {
        tv_sec: 0,
        tv_nsec: 0,
    };
    let rc = unsafe { clock_gettime(CLOCK_MONOTONIC, &mut ts) };
    if rc == 0 {
        (ts.tv_sec as i64)
            .saturating_mul(1_000_000)
            .saturating_add((ts.tv_nsec as i64) / 1_000)
    } else {
        0
    }
}

/// Returns `CLOCK_MONOTONIC` timestamp in milliseconds.
#[inline]
pub fn monotonic_time_ms() -> u64 {
    (monotonic_time_us().max(0) as u64) / 1_000
}

/// Duplicates a POSIX file descriptor so Rust owns an independent descriptor lifecycle.
pub fn dup_fd(fd: i32) -> Result<OwnedFd, String> {
    if fd < 0 {
        return Err("invalid negative fd".into());
    }
    let new_fd = unsafe { dup(fd as c_int) };
    if new_fd < 0 {
        return Err(format!("dup({fd}) failed"));
    }
    Ok(OwnedFd(new_fd))
}

/// RAII wrapper around a POSIX file descriptor.
pub struct OwnedFd(c_int);

impl OwnedFd {
    #[inline]
    pub fn as_raw(&self) -> i32 {
        self.0
    }
}

impl Drop for OwnedFd {
    fn drop(&mut self) {
        if self.0 >= 0 {
            unsafe {
                close(self.0);
            }
            self.0 = -1;
        }
    }
}

/// Ensures the Android NDK Binder thread pool is running (required for Codec2 IPC callbacks
/// when running outside an Android app Zygote process; idempotent inside an app process).
pub fn ensure_binder_thread_pool() {
    static INIT: OnceLock<()> = OnceLock::new();
    INIT.get_or_init(|| {
        if let Ok(lib) = DynLib::open("libbinder_ndk.so") {
            if let Some(start_pool) =
                unsafe { lib.opt_sym::<unsafe extern "C" fn()>("ABinderProcess_startThreadPool") }
            {
                unsafe { start_pool() };
            }
        }
    });
}

// --- Android logcat integration ---

type AndroidLogWriteFn = unsafe extern "C" fn(c_int, *const c_char, *const c_char) -> c_int;

static LOG_WRITE: OnceLock<Option<AndroidLogWriteFn>> = OnceLock::new();

fn log_write_fn() -> Option<AndroidLogWriteFn> {
    *LOG_WRITE.get_or_init(|| {
        let lib = DynLib::open("liblog.so").ok()?;
        unsafe { lib.opt_sym::<AndroidLogWriteFn>("__android_log_write") }
    })
}

pub const LOG_INFO: i32 = 4;
pub const LOG_WARN: i32 = 5;
pub const LOG_ERROR: i32 = 6;

pub fn android_log(prio: i32, tag: &str, msg: &str) {
    if std::env::var_os("RECORDERX_STDERR_LOG").is_some() {
        eprintln!("[{tag}] {msg}");
    }
    if let Some(f) = log_write_fn() {
        if let (Ok(ctag), Ok(cmsg)) = (CString::new(tag), CString::new(msg)) {
            unsafe {
                f(prio as c_int, ctag.as_ptr(), cmsg.as_ptr());
            }
            return;
        }
    }
    eprintln!("[{tag}] {msg}");
}

#[macro_export]
macro_rules! log_i {
    ($($arg:tt)*) => {
        $crate::ndk::sys::android_log($crate::ndk::sys::LOG_INFO, "RecorderX_Rust", &format!($($arg)*))
    };
}

#[macro_export]
macro_rules! log_w {
    ($($arg:tt)*) => {
        $crate::ndk::sys::android_log($crate::ndk::sys::LOG_WARN, "RecorderX_Rust", &format!($($arg)*))
    };
}

#[macro_export]
macro_rules! log_e {
    ($($arg:tt)*) => {
        $crate::ndk::sys::android_log($crate::ndk::sys::LOG_ERROR, "RecorderX_Rust", &format!($($arg)*))
    };
}
