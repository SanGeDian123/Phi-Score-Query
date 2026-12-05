// SPDX-License-Identifier: MPL-2.0
extern "C" {
    fn psq_blur_shadow_alpha(
        alpha: *mut u8, work: *mut u8, sums: *mut u32, width: usize, height: usize,
        rx: *const u32, ry: *const u32,
    );
}

/// Apply five transparent-border box blurs to an eight-bit opacity plane.
pub fn blur(alpha: &mut [u8], width: usize, height: usize, rx: &[u32; 5], ry: &[u32; 5]) {
    assert!(width > 0 && height > 0);
    assert_eq!(width.checked_mul(height), Some(alpha.len()));
    assert!(rx.iter().chain(ry).all(|&r| r <= 64));
    let mut work = vec![0u8; alpha.len()];
    let mut sums = vec![0u32; width];
    // SAFETY: the non-overlapping planes each contain width*height bytes, sums
    // contains width counters, and both radius tables remain live for five steps.
    unsafe {
        psq_blur_shadow_alpha(alpha.as_mut_ptr(), work.as_mut_ptr(), sums.as_mut_ptr(),
            width, height, rx.as_ptr(), ry.as_ptr());
    }
}
