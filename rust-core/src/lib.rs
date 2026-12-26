//! LspLedger Rust Core Engine
//!
//! Planned responsibilities once `rustup` + `cargo-ndk` (aarch64-linux-android) are installed:
//! 1. High-speed local rule DSL & regex matching
//! 2. Multi-channel bill deduplication & merging (time window + amount + merchant)
//! 3. WeChat / Alipay CSV & Qianji backup import/export
//! 4. Local encrypted backup & WebDAV diffing
//!
//! Build for Android arm64-v8a:
//!   cargo ndk -t arm64-v8a -o ../app/src/main/jniLibs build --release

/// Placeholder rule evaluation entrypoint (to be exposed via JNI / UniFFI).
pub fn evaluate_raw_bill(source: &str, raw_text: &str) -> String {
    format!("{{\"source\":\"{}\",\"matched\":false,\"raw_len\":{}}}", source, raw_text.len())
}
