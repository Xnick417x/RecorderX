//! Zero-GC JNI bridge exporting RecorderX's pure-Rust UI engine to
//! `com.zygisk_enc.RecorderX.RustUiBridge`.

use std::ffi::c_void;
use std::ptr;

use crate::ui::state::UiEngine;

pub type JniEnvPtr = *mut *const *const c_void;
pub type JObject = *mut c_void;
pub type JClass = *mut c_void;
pub type JIntArray = *mut c_void;
pub type JInt = i32;
pub type JLong = i64;
pub type JFloat = f32;

// Verified directly against JDK `jni.h` `struct JNINativeInterface_`
const JNI_VTABLE_GET_ARRAY_LENGTH: usize = 171;
const JNI_VTABLE_NEW_INT_ARRAY: usize = 179;
const JNI_VTABLE_GET_INT_ARRAY_REGION: usize = 203;
const JNI_VTABLE_SET_INT_ARRAY_REGION: usize = 211;
const JNI_VTABLE_GET_DIRECT_BUFFER_ADDRESS: usize = 230;
const JNI_VTABLE_GET_DIRECT_BUFFER_CAPACITY: usize = 231;

/// Flag packed into bit 30 of `nativeUiTickAndDraw` return value when another frame is needed.
const DRAW_FLAG_NEEDS_NEXT_FRAME: i32 = 1 << 30;
const DRAW_LEN_MASK: i32 = DRAW_FLAG_NEEDS_NEXT_FRAME - 1;

#[inline]
unsafe fn ui_mut<'a>(handle: JLong) -> Option<&'a mut UiEngine> {
    if handle == 0 {
        None
    } else {
        Some(&mut *(handle as *mut UiEngine))
    }
}

unsafe fn jni_new_int_array(env: JniEnvPtr, values: &[JInt]) -> JIntArray {
    if env.is_null() || (*env).is_null() {
        return ptr::null_mut();
    }
    let new_ptr = *(*env).add(JNI_VTABLE_NEW_INT_ARRAY);
    let set_ptr = *(*env).add(JNI_VTABLE_SET_INT_ARRAY_REGION);
    if new_ptr.is_null() || set_ptr.is_null() {
        return ptr::null_mut();
    }
    let new_arr: unsafe extern "C" fn(JniEnvPtr, JInt) -> JIntArray =
        std::mem::transmute(new_ptr);
    let set_region: unsafe extern "C" fn(JniEnvPtr, JIntArray, JInt, JInt, *const JInt) =
        std::mem::transmute(set_ptr);
    let arr = new_arr(env, values.len() as JInt);
    if arr.is_null() {
        return ptr::null_mut();
    }
    if !values.is_empty() {
        set_region(env, arr, 0, values.len() as JInt, values.as_ptr());
    }
    arr
}

unsafe fn jni_read_int_array(env: JniEnvPtr, arr: JIntArray, dst: &mut [JInt]) -> usize {
    if env.is_null() || (*env).is_null() || arr.is_null() {
        return 0;
    }
    let len_ptr = *(*env).add(JNI_VTABLE_GET_ARRAY_LENGTH);
    let get_ptr = *(*env).add(JNI_VTABLE_GET_INT_ARRAY_REGION);
    if len_ptr.is_null() || get_ptr.is_null() {
        return 0;
    }
    let get_len: unsafe extern "C" fn(JniEnvPtr, JIntArray) -> JInt =
        std::mem::transmute(len_ptr);
    let get_region: unsafe extern "C" fn(JniEnvPtr, JIntArray, JInt, JInt, *mut JInt) =
        std::mem::transmute(get_ptr);

    let len = get_len(env, arr).max(0) as usize;
    let n = len.min(dst.len());
    if n > 0 {
        get_region(env, arr, 0, n as JInt, dst.as_mut_ptr());
    }
    n
}

unsafe fn jni_direct_buffer_mut<'a>(env: JniEnvPtr, buf: JObject) -> Option<&'a mut [u8]> {
    if env.is_null() || (*env).is_null() || buf.is_null() {
        return None;
    }
    let addr_ptr = *(*env).add(JNI_VTABLE_GET_DIRECT_BUFFER_ADDRESS);
    let cap_ptr = *(*env).add(JNI_VTABLE_GET_DIRECT_BUFFER_CAPACITY);
    if addr_ptr.is_null() || cap_ptr.is_null() {
        return None;
    }
    let get_addr: unsafe extern "C" fn(JniEnvPtr, JObject) -> *mut c_void =
        std::mem::transmute(addr_ptr);
    let get_cap: unsafe extern "C" fn(JniEnvPtr, JObject) -> JLong =
        std::mem::transmute(cap_ptr);

    let raw = get_addr(env, buf) as *mut u8;
    let cap = get_cap(env, buf);
    if raw.is_null() || cap <= 0 {
        return None;
    }
    Some(std::slice::from_raw_parts_mut(raw, cap as usize))
}

#[no_mangle]
pub extern "C" fn Java_com_zygisk_1enc_RecorderX_RustUiBridge_nativeUiCreate(
    _env: JniEnvPtr,
    _cls: JClass,
) -> JLong {
    Box::into_raw(Box::new(UiEngine::new())) as JLong
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_RustUiBridge_nativeUiDestroy(
    _env: JniEnvPtr,
    _cls: JClass,
    handle: JLong,
) {
    if handle != 0 {
        drop(Box::from_raw(handle as *mut UiEngine));
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_RustUiBridge_nativeUiSetViewport(
    _env: JniEnvPtr,
    _cls: JClass,
    handle: JLong,
    width: JFloat,
    height: JFloat,
    density: JFloat,
    top_inset: JFloat,
    bottom_inset: JFloat,
) {
    if let Some(ui) = ui_mut(handle) {
        ui.set_viewport(width, height, density, top_inset, bottom_inset);
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_RustUiBridge_nativeUiSyncState(
    env: JniEnvPtr,
    _cls: JClass,
    handle: JLong,
    state_ints: JIntArray,
) {
    let Some(ui) = ui_mut(handle) else {
        return;
    };
    let mut buf = [0i32; 24];
    let n = jni_read_int_array(env, state_ints, &mut buf);
    ui.settings.apply_ints(&buf[..n]);
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_RustUiBridge_nativeUiTouch(
    env: JniEnvPtr,
    _cls: JClass,
    handle: JLong,
    action: JInt,
    x: JFloat,
    y: JFloat,
    event_time_ms: JLong,
) -> JIntArray {
    let Some(ui) = ui_mut(handle) else {
        return ptr::null_mut();
    };
    let actions = ui.handle_touch(action, x, y, event_time_ms);
    if actions.is_empty() {
        return ptr::null_mut();
    }
    let mut flat = Vec::with_capacity(actions.len() * 2);
    for a in actions {
        flat.push(a.id as JInt);
        flat.push(a.arg);
    }
    jni_new_int_array(env, &flat)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_RustUiBridge_nativeUiTickAndDraw(
    env: JniEnvPtr,
    _cls: JClass,
    handle: JLong,
    dt_ms: JFloat,
    out_direct_buf: JObject,
) -> JInt {
    let Some(ui) = ui_mut(handle) else {
        return 0;
    };
    let needs_next = ui.tick(dt_ms);
    ui.layout_and_draw();

    let bytes = ui.draw_list.as_bytes();
    let Some(dst) = jni_direct_buffer_mut(env, out_direct_buf) else {
        return 0;
    };
    if bytes.len() > dst.len() {
        return -(bytes.len() as JInt);
    }
    dst[..bytes.len()].copy_from_slice(bytes);
    let len = (bytes.len() as JInt) & DRAW_LEN_MASK;
    if needs_next {
        len | DRAW_FLAG_NEEDS_NEXT_FRAME
    } else {
        len
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_RustUiBridge_nativeUiGetA11yNodes(
    env: JniEnvPtr,
    _cls: JClass,
    handle: JLong,
) -> JIntArray {
    let Some(ui) = ui_mut(handle) else {
        return ptr::null_mut();
    };
    let nodes = ui.visible_a11y_nodes();
    jni_new_int_array(env, &nodes)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_RustUiBridge_nativeUiActivateA11yNode(
    env: JniEnvPtr,
    _cls: JClass,
    handle: JLong,
    a11y_id: JInt,
) -> JIntArray {
    let Some(ui) = ui_mut(handle) else {
        return ptr::null_mut();
    };
    let Some(act) = ui.activate_a11y_node(a11y_id) else {
        return ptr::null_mut();
    };
    jni_new_int_array(env, &[act.id as JInt, act.arg])
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_RustUiBridge_nativeUiDismissModal(
    _env: JniEnvPtr,
    _cls: JClass,
    handle: JLong,
) -> u8 {
    let Some(ui) = ui_mut(handle) else {
        return 0;
    };
    if ui.dismiss_modal() { 1 } else { 0 }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_RustUiBridge_nativeUiSetAboutMetrics(
    _env: JniEnvPtr,
    _cls: JClass,
    handle: JLong,
    body_h: JFloat,
    thanks_h: JFloat,
) {
    if let Some(ui) = ui_mut(handle) {
        ui.about_body_h = body_h.max(0.0);
        ui.about_thanks_h = thanks_h.max(0.0);
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_RustUiBridge_nativeUiSetOverlayNoteHeight(
    _env: JniEnvPtr,
    _cls: JClass,
    handle: JLong,
    note_h: JFloat,
) {
    if let Some(ui) = ui_mut(handle) {
        ui.overlay_note_h = note_h.max(0.0);
    }
}
