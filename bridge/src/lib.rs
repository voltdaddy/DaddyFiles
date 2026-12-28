//! The door for Kotlin. Everything behind it is in `api`.

use jni::JNIEnv;
use jni::objects::{JObject, JString};
use jni::sys::jstring;

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_daddyfiles_app_Core_call(mut env: JNIEnv, _: JObject, request: JString) -> jstring {
    let request: String = env.get_string(&request).map(Into::into).unwrap_or_default();
    env.new_string(api::answer(&request)).map_or(std::ptr::null_mut(), |s| s.into_raw())
}
