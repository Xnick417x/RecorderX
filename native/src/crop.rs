//! Zero-EGL RGBA_8888 region crop & scale blitter.
//!
//! Replaces Java `RegionCropPipeline`'s `Bitmap` allocations with direct stride-aware
//! row `copy_from_slice` blitting (1:1 zero-scale path) and fixed-point scaling fallback
//! into an `ANativeWindow_Buffer`.

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct PixelRect {
    pub left: u32,
    pub top: u32,
    pub right: u32,
    pub bottom: u32,
}

impl PixelRect {
    pub fn width(self) -> u32 {
        self.right.saturating_sub(self.left)
    }

    pub fn height(self) -> u32 {
        self.bottom.saturating_sub(self.top)
    }

    /// Clamps crop rect within `[0..src_w] x [0..src_h]` with at least a 16x16 region.
    pub fn sanitized(self, src_w: u32, src_h: u32) -> Self {
        let sw = src_w.max(16);
        let sh = src_h.max(16);
        let left = self.left.min(sw.saturating_sub(16));
        let top = self.top.min(sh.saturating_sub(16));
        let right = self.right.clamp(left + 16, sw);
        let bottom = self.bottom.clamp(top + 16, sh);
        Self {
            left,
            top,
            right,
            bottom,
        }
    }
}

/// Blits `crop` from an RGBA_8888 source plane into an RGBA_8888 destination buffer.
///
/// - `src_row_stride_bytes` and `dst_row_stride_bytes` are in **bytes** (may include GPU/gralloc padding).
/// - Fast path: when `crop.width() == dst_w && crop.height() == dst_h`, performs contiguous row `copy_from_slice`
///   (compiles to ARM64 NEON `memcpy`).
/// - Scaled path: uses fixed-point 16.16 nearest-neighbor sampling with zero heap allocations.
pub fn crop_rgba_8888(
    src: &[u8],
    src_w: u32,
    src_h: u32,
    src_row_stride_bytes: usize,
    crop: PixelRect,
    dst: &mut [u8],
    dst_w: u32,
    dst_h: u32,
    dst_row_stride_bytes: usize,
) -> Result<(), &'static str> {
    if src_w == 0 || src_h == 0 || dst_w == 0 || dst_h == 0 {
        return Err("zero dimension");
    }
    let rect = crop.sanitized(src_w, src_h);
    let cw = rect.width() as usize;
    let ch = rect.height() as usize;
    let dw = dst_w as usize;
    let dh = dst_h as usize;

    let min_src_len = ((rect.bottom as usize).saturating_sub(1))
        .saturating_mul(src_row_stride_bytes)
        .saturating_add((rect.right as usize).saturating_mul(4));
    let min_dst_len = (dh.saturating_sub(1))
        .saturating_mul(dst_row_stride_bytes)
        .saturating_add(dw.saturating_mul(4));

    if src_row_stride_bytes < (src_w as usize) * 4 || src.len() < min_src_len {
        return Err("source buffer too small for stride/rect");
    }
    if dst_row_stride_bytes < dw * 4 || dst.len() < min_dst_len {
        return Err("destination buffer too small for stride/dims");
    }

    if cw == dw && ch == dh {
        // 1:1 unscaled fast path: contiguous row memcpy
        let row_bytes = dw * 4;
        let src_x_off = (rect.left as usize) * 4;
        for y in 0..dh {
            let src_start = ((rect.top as usize) + y) * src_row_stride_bytes + src_x_off;
            let dst_start = y * dst_row_stride_bytes;
            dst[dst_start..dst_start + row_bytes]
                .copy_from_slice(&src[src_start..src_start + row_bytes]);
        }
    } else {
        // 16.16 fixed-point scaled blit (zero heap alloc)
        let x_step = (((cw as u64) << 16) / (dw as u64)).max(1);
        let y_step = (((ch as u64) << 16) / (dh as u64)).max(1);
        let mut sy_fp: u64 = 0;

        for y in 0..dh {
            let sy = (rect.top as usize) + ((sy_fp >> 16) as usize).min(ch - 1);
            let src_row_base = sy * src_row_stride_bytes;
            let dst_row_base = y * dst_row_stride_bytes;
            let mut sx_fp: u64 = 0;
            for x in 0..dw {
                let sx = (rect.left as usize) + ((sx_fp >> 16) as usize).min(cw - 1);
                let s_off = src_row_base + sx * 4;
                let d_off = dst_row_base + x * 4;
                dst[d_off..d_off + 4].copy_from_slice(&src[s_off..s_off + 4]);
                sx_fp += x_step;
            }
            sy_fp += y_step;
        }
    }

    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fast_1to1_crop_with_padded_strides() {
        let src_w = 64u32;
        let src_h = 64u32;
        let src_stride = 320usize; // 64*4 = 256 + 64 bytes padding
        let mut src = vec![0u8; src_stride * (src_h as usize)];

        // Paint unique marker at (x, y)
        for y in 0..src_h as usize {
            for x in 0..src_w as usize {
                let off = y * src_stride + x * 4;
                src[off] = x as u8;
                src[off + 1] = y as u8;
                src[off + 2] = 0xAA;
                src[off + 3] = 0xFF;
            }
        }

        let rect = PixelRect {
            left: 10,
            top: 20,
            right: 42,
            bottom: 52,
        };
        let dst_w = 32u32;
        let dst_h = 32u32;
        let dst_stride = 192usize; // padded destination stride
        let mut dst = vec![0u8; dst_stride * (dst_h as usize)];

        crop_rgba_8888(&src, src_w, src_h, src_stride, rect, &mut dst, dst_w, dst_h, dst_stride)
            .unwrap();

        for y in 0..dst_h as usize {
            for x in 0..dst_w as usize {
                let off = y * dst_stride + x * 4;
                assert_eq!(dst[off], (10 + x) as u8);
                assert_eq!(dst[off + 1], (20 + y) as u8);
                assert_eq!(dst[off + 2], 0xAA);
                assert_eq!(dst[off + 3], 0xFF);
            }
        }
    }

    #[test]
    fn scaled_crop_maps_corners() {
        let src_w = 32u32;
        let src_h = 32u32;
        let src_stride = (src_w as usize) * 4;
        let mut src = vec![0u8; src_stride * (src_h as usize)];
        for y in 0..32usize {
            for x in 0..32usize {
                let off = y * src_stride + x * 4;
                src[off] = if x < 16 { 10 } else { 200 };
                src[off + 1] = if y < 16 { 20 } else { 220 };
                src[off + 2] = 0;
                src[off + 3] = 255;
            }
        }
        let rect = PixelRect {
            left: 0,
            top: 0,
            right: 32,
            bottom: 32,
        };
        let mut dst = vec![0u8; 16 * 16 * 4];
        crop_rgba_8888(&src, src_w, src_h, src_stride, rect, &mut dst, 16, 16, 16 * 4).unwrap();
        // Top-left quadrant
        assert_eq!(dst[0], 10);
        assert_eq!(dst[1], 20);
        // Bottom-right quadrant
        let br = (15 * 16 + 15) * 4;
        assert_eq!(dst[br], 200);
        assert_eq!(dst[br + 1], 220);
    }
}
