// TUZION MIT; self-authored scalar reference; no external crates.
const INVALID: u64 = 2u64 << 32;
fn finite(x: f32) -> bool { x.is_finite() }
fn clamp(x: f32, lo: f32, hi: f32) -> f32 {
    if x <= lo { lo } else if x >= hi { hi } else { x }
}
fn ok(x: f32) -> u64 { (1u64 << 32) | (x.to_bits() as u64) }
#[no_mangle]
pub extern "C" fn tuz_kernel_abi_version() -> u32 { 1 }
#[no_mangle]
pub extern "C" fn tuz_ease_v1(t: f32, curve: u32) -> u64 {
    if !finite(t) || curve > 1 { return INVALID; }
    let u = clamp(t, 0.0, 1.0);
    ok(if curve == 0 { u } else { (u * u) * (3.0 - 2.0 * u) })
}
#[no_mangle]
pub extern "C" fn tuz_crop_v1(image_aspect: f32, viewport_aspect: f32,
                              pan: f32, axis: u32, component: u32) -> u64 {
    if !finite(image_aspect) || !finite(viewport_aspect) || !finite(pan)
        || image_aspect < 0.015625 || image_aspect > 64.0
        || viewport_aspect < 0.015625 || viewport_aspect > 64.0
        || axis > 1 || component > 1 { return INVALID; }
    let span = if axis == 0 {
        if image_aspect > viewport_aspect { viewport_aspect / image_aspect } else { 1.0 }
    } else if viewport_aspect > image_aspect { image_aspect / viewport_aspect } else { 1.0 };
    let offset = (1.0 - span) * ((clamp(pan, -1.0, 1.0) + 1.0) * 0.5);
    ok(if component == 0 { span } else { offset })
}
