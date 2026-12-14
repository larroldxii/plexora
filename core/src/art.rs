//! Cover art resizing. Output is always baseline JPEG, which Rockbox and older players need.

use anyhow::Result;
use image::codecs::jpeg::JpegEncoder;
use image::imageops::FilterType;

/// Resize to exactly `size`×`size`, cropping the edges if the image isn't square
/// (same as the Cover Art Extractor's Rockbox output).
pub fn square_jpeg(bytes: &[u8], size: u32, quality: u8) -> Result<Vec<u8>> {
    let img = image::load_from_memory(bytes)?;
    let img = img.resize_to_fill(size, size, FilterType::Lanczos3);
    encode(&img, quality)
}

/// Shrink to fit inside `max`×`max` (never enlarges), keeping the aspect ratio.
pub fn fit_jpeg(bytes: &[u8], max: u32, quality: u8) -> Result<Vec<u8>> {
    let img = image::load_from_memory(bytes)?;
    let img = if img.width() > max || img.height() > max {
        img.resize(max, max, FilterType::Lanczos3)
    } else {
        img
    };
    encode(&img, quality)
}

fn encode(img: &image::DynamicImage, quality: u8) -> Result<Vec<u8>> {
    let rgb = img.to_rgb8();
    let mut out = Vec::new();
    let enc = JpegEncoder::new_with_quality(&mut out, quality);
    rgb.write_with_encoder(enc)?;
    Ok(out)
}
