//! The door for Kotlin. Everything behind it is in `api`.

use jni::JNIEnv;
use jni::objects::{JByteBuffer, JObject, JString};
use jni::sys::{jint, jstring};

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_daddyfiles_app_Core_call(mut env: JNIEnv, _: JObject, request: JString) -> jstring {
    let request: String = env.get_string(&request).map(Into::into).unwrap_or_default();
    env.new_string(api::answer(&request)).map_or(std::ptr::null_mut(), |s| s.into_raw())
}

/// What a code in front of the camera says, or `null`. The picture stays where the camera put it.
#[unsafe(no_mangle)]
pub extern "system" fn Java_org_daddyfiles_app_Core_scan(env: JNIEnv, _: JObject, light: JByteBuffer, width: jint, height: jint, wide: jint) -> jstring {
    let nothing = std::ptr::null_mut();
    let (Ok(at), Ok(size)) = (env.get_direct_buffer_address(&light), env.get_direct_buffer_capacity(&light)) else { return nothing };
    if at.is_null() || width <= 0 || height <= 0 || wide <= 0 {
        return nothing;
    }
    // The camera does not write into this picture again before Kotlin gives it back, which it does after this call.
    let light = unsafe { std::slice::from_raw_parts(at, size) };
    api::scan(light, width as usize, height as usize, wide as usize).and_then(|t| env.new_string(t).ok()).map_or(nothing, |s| s.into_raw())
}
