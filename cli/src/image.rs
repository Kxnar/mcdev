//! Compares PNGs, for example a frame with one kept from an earlier run.

use crate::link::Error;
use serde_json::{Value, json};
use std::fs::{self, File};
use std::io::{BufReader, BufWriter};
use std::path::Path;

pub struct Picture {
    pub width: u32,
    pub height: u32,
    /// Four bytes a pixel, red first.
    pub pixels: Vec<u8>,
}

pub fn read(path: &Path) -> Result<Picture, Error> {
    let bad = |e: String| Error::new("bad_image", format!("{}: {e}", path.display()));
    let mut decoder = png::Decoder::new(BufReader::new(File::open(path).map_err(|e| bad(e.to_string()))?));
    decoder.set_transformations(png::Transformations::normalize_to_color8() | png::Transformations::ALPHA);
    let mut reader = decoder.read_info().map_err(|e| bad(e.to_string()))?;
    let mut raw = vec![0; reader.output_buffer_size().ok_or_else(|| bad("too large".into()))?];
    let info = reader.next_frame(&mut raw).map_err(|e| bad(e.to_string()))?;
    raw.truncate(info.buffer_size());
    let pixels = match info.color_type {
        png::ColorType::Rgba => raw,
        png::ColorType::GrayscaleAlpha => raw.chunks_exact(2).flat_map(|p| [p[0], p[0], p[0], p[1]]).collect(),
        other => return Err(bad(format!("unexpected colour type {other:?}"))),
    };
    Ok(Picture { width: info.width, height: info.height, pixels })
}

pub fn write(path: &Path, picture: &Picture) -> Result<(), Error> {
    let failed = |e: String| Error::new("write_failed", format!("{}: {e}", path.display()));
    let file = File::create(path).map_err(|e| failed(e.to_string()))?;
    let mut encoder = png::Encoder::new(BufWriter::new(file), picture.width, picture.height);
    encoder.set_color(png::ColorType::Rgba);
    encoder.set_depth(png::BitDepth::Eight);
    encoder.write_header().and_then(|mut w| w.write_image_data(&picture.pixels)).map_err(|e| failed(e.to_string()))
}

/// What differs, and a picture of it: the first image dimmed, with changed pixels in red.
pub fn compare(a: &Picture, b: &Picture, threshold: u8) -> (Value, Option<Picture>) {
    if (a.width, a.height) != (b.width, b.height) {
        return (json!({"changed_share": 1.0, "sizes": [[a.width, a.height], [b.width, b.height]]}), None);
    }
    let (mut changed, mut most) = (0u64, 0u8);
    let (mut left, mut top, mut right, mut bottom) = (u32::MAX, u32::MAX, 0, 0);
    let mut marked = Vec::with_capacity(a.pixels.len());
    for (i, (p, q)) in a.pixels.chunks_exact(4).zip(b.pixels.chunks_exact(4)).enumerate() {
        let difference = p.iter().zip(q).map(|(x, y)| x.abs_diff(*y)).max().unwrap_or(0);
        most = most.max(difference);
        if difference > threshold {
            changed += 1;
            let (x, y) = (i as u32 % a.width, i as u32 / a.width);
            (left, top, right, bottom) = (left.min(x), top.min(y), right.max(x), bottom.max(y));
            marked.extend([255, 0, 0, 255]);
        } else {
            marked.extend([p[0] / 4, p[1] / 4, p[2] / 4, 255]);
        }
    }
    let total = u64::from(a.width) * u64::from(a.height);
    let mut out = json!({"width": a.width, "height": a.height, "changed_pixels": changed, "changed_share": changed as f64 / total.max(1) as f64, "largest_difference": most});
    if changed > 0 {
        out["bounds"] = json!([left, top, right - left + 1, bottom - top + 1]);
    }
    (out, Some(Picture { width: a.width, height: a.height, pixels: marked }))
}

pub fn diff(a: &Path, b: &Path, out: Option<&Path>, threshold: u8) -> Result<Value, Error> {
    let (mut result, marked) = compare(&read(a)?, &read(b)?, threshold);
    if let (Some(out), Some(marked)) = (out, marked) {
        write(out, &marked)?;
        result["diff"] = json!(out);
    }
    Ok(result)
}

/// Checks a new frame against the one kept in the project, or keeps it.
pub fn snapshot(root: &Path, scratch: &Path, name: &str, png: &[u8], update: bool, threshold: u8, allow: f64) -> Result<Value, Error> {
    if name.is_empty() || !name.bytes().all(|b| b.is_ascii_alphanumeric() || b"-_.".contains(&b)) || name.starts_with('.') {
        return Err(Error::new("bad_request", "a snapshot's name may hold letters, digits, -, _ and ."));
    }
    let failed = |e: std::io::Error| Error::new("write_failed", e.to_string());
    let kept = root.join("snapshots").join(format!("{name}.png"));
    if update {
        fs::create_dir_all(kept.parent().unwrap()).and_then(|()| fs::write(&kept, png)).map_err(failed)?;
        return Ok(json!({"snapshot": kept, "updated": true}));
    }
    if !kept.is_file() {
        return Err(Error::new("no_snapshot", format!("{} does not exist, make it with --update", kept.display())));
    }
    let dir = scratch.join("snapshots");
    let (actual, marked) = (dir.join(format!("{name}.png")), dir.join(format!("{name}.diff.png")));
    fs::create_dir_all(&dir).and_then(|()| fs::write(&actual, png)).map_err(failed)?;
    let mut result = diff(&kept, &actual, Some(&marked), threshold)?;
    result["snapshot"] = json!(kept);
    result["actual"] = json!(actual);
    if result["changed_share"].as_f64().unwrap_or(1.0) > allow {
        return Err(Error { code: "snapshot_differs".into(), message: format!("the frame differs from {}", kept.display()), detail: Some(result) });
    }
    Ok(result)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn differences_are_counted_and_located() {
        let a = Picture { width: 3, height: 2, pixels: vec![100; 24] };
        let mut b = Picture { width: 3, height: 2, pixels: vec![100; 24] };
        assert_eq!(compare(&a, &b, 0).0["changed_pixels"], 0);
        b.pixels[4 * 4] = 120;
        b.pixels[5 * 4] = 103;
        let (result, marked) = compare(&a, &b, 8);
        assert_eq!((&result["changed_pixels"], &result["largest_difference"]), (&json!(1), &json!(20)));
        assert_eq!(result["bounds"], json!([1, 1, 1, 1]));
        assert_eq!(&marked.unwrap().pixels[16..20], [255, 0, 0, 255]);
        assert_eq!(compare(&a, &Picture { width: 2, height: 3, pixels: vec![100; 24] }, 0).0["changed_share"], 1.0);
    }
}
