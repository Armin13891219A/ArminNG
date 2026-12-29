use std::fs::{self, File};
use std::io::{BufWriter, Write};
use std::path::Path;

/// Render the ArminNg rounded-corner Windows app icon into an RGBA pixel buffer.
/// Matches the rounded-corner dark tile, hairline bevel, 4 amber ticks, white reticle ring & center dot.
fn render_rounded_icon_rgba(size: u32) -> Vec<u8> {
    let s = size as usize;
    let mut buf = vec![0u8; s * s * 4];
    let sf = size as f64;
    let cx = (sf - 1.0) / 2.0;
    let cy = (sf - 1.0) / 2.0;
    let pad = (sf * 0.03).max(0.5);
    let half = sf / 2.0 - pad;
    let r_corner = sf * 0.24;
    let ring_r = sf * 0.21;
    let ring_half = (sf * 0.035).max(1.2);
    let dot_r = sf * 0.082;
    let tick_thick = (sf * 0.038).max(1.3);
    let tick_inner = sf * 0.255;
    let tick_outer = sf * 0.405;

    for y in 0..s {
        for x in 0..s {
            let idx = (y * s + x) * 4;
            let xf = x as f64;
            let yf = y as f64;
            let dx = (xf - cx).abs();
            let dy = (yf - cy).abs();

            let qx = dx - (half - r_corner);
            let qy = dy - (half - r_corner);
            let dist_rect = qx.max(0.0).hypot(qy.max(0.0)) + qx.max(qy).min(0.0) - r_corner;

            if dist_rect > 0.85 {
                continue;
            }

            let alpha_f = (0.65 - dist_rect).clamp(0.0, 1.0);
            let a = (alpha_f * 255.0).round() as u8;

            let dist_center = (xf - cx).hypot(yf - cy);
            let mut r: f64 = 12.0;
            let mut g: f64 = 13.0;
            let mut b: f64 = 18.0;

            if dist_rect > -1.75 {
                let border_t = ((dist_rect + 1.75) / 1.75).clamp(0.0, 1.0);
                r += 34.0 * border_t;
                g += 36.0 * border_t;
                b += 46.0 * border_t;
            }

            let v_cov = ((tick_thick - dx + 0.5).clamp(0.0, 1.0))
                * ((dy - tick_inner + 0.5).clamp(0.0, 1.0))
                * ((tick_outer - dy + 0.5).clamp(0.0, 1.0));
            let h_cov = ((tick_thick - dy + 0.5).clamp(0.0, 1.0))
                * ((dx - tick_inner + 0.5).clamp(0.0, 1.0))
                * ((tick_outer - dx + 0.5).clamp(0.0, 1.0));
            let tick_cov = v_cov.max(h_cov);
            if tick_cov > 0.0 {
                r = r * (1.0 - tick_cov) + 245.0 * tick_cov;
                g = g * (1.0 - tick_cov) + 197.0 * tick_cov;
                b = b * (1.0 - tick_cov) + 24.0 * tick_cov;
            }

            let ring_dist = (dist_center - ring_r).abs();
            let ring_cov = (ring_half - ring_dist + 0.6).clamp(0.0, 1.0);
            if ring_cov > 0.0 {
                r = r * (1.0 - ring_cov) + 244.0 * ring_cov;
                g = g * (1.0 - ring_cov) + 241.0 * ring_cov;
                b = b * (1.0 - ring_cov) + 232.0 * ring_cov;
            }

            let dot_cov = (dot_r - dist_center + 0.6).clamp(0.0, 1.0);
            if dot_cov > 0.0 {
                r = r * (1.0 - dot_cov) + 244.0 * dot_cov;
                g = g * (1.0 - dot_cov) + 241.0 * dot_cov;
                b = b * (1.0 - dot_cov) + 232.0 * dot_cov;
            }

            buf[idx] = r.round().clamp(0.0, 255.0) as u8;
            buf[idx + 1] = g.round().clamp(0.0, 255.0) as u8;
            buf[idx + 2] = b.round().clamp(0.0, 255.0) as u8;
            buf[idx + 3] = a;
        }
    }

    buf
}

fn encode_png_bytes(size: u32) -> Vec<u8> {
    let rgba = render_rounded_icon_rgba(size);
    let mut out = Vec::new();
    {
        let mut encoder = png::Encoder::new(&mut out, size, size);
        encoder.set_color(png::ColorType::Rgba);
        encoder.set_depth(png::BitDepth::Eight);
        let mut writer = encoder.write_header().expect("PNG header");
        writer.write_image_data(&rgba).expect("PNG data");
    }
    out
}

fn write_multi_size_ico(path: &Path, sizes: &[u32]) {
    let pngs: Vec<(u32, Vec<u8>)> = sizes.iter().map(|&s| (s, encode_png_bytes(s))).collect();
    let count = pngs.len() as u16;
    let file = File::create(path).expect("create icon.ico");
    let mut w = BufWriter::new(file);

    // ICONDIR header
    w.write_all(&[0, 0, 1, 0]).unwrap();
    w.write_all(&count.to_le_bytes()).unwrap();

    // ICONDIRENTRY table (16 bytes per image)
    let mut offset: u32 = 6 + (16 * pngs.len() as u32);
    for (size, data) in &pngs {
        let dim = if *size >= 256 { 0u8 } else { *size as u8 };
        w.write_all(&[dim, dim, 0, 0]).unwrap();
        w.write_all(&1u16.to_le_bytes()).unwrap(); // color planes
        w.write_all(&32u16.to_le_bytes()).unwrap(); // bits per pixel
        w.write_all(&(data.len() as u32).to_le_bytes()).unwrap();
        w.write_all(&offset.to_le_bytes()).unwrap();
        offset += data.len() as u32;
    }

    // Embedded PNG payloads (full 32-bit RGBA alpha + rounded corners on Windows)
    for (_, data) in &pngs {
        w.write_all(data).unwrap();
    }
    w.flush().unwrap();
}

fn generate_rounded_icons() {
    let icons_dir = Path::new("icons");
    fs::create_dir_all(icons_dir).expect("create icons dir");

    fs::write(icons_dir.join("32x32.png"), encode_png_bytes(32)).expect("32x32.png");
    fs::write(icons_dir.join("128x128.png"), encode_png_bytes(128)).expect("128x128.png");
    fs::write(icons_dir.join("128x128@2x.png"), encode_png_bytes(256)).expect("128x128@2x.png");
    fs::write(icons_dir.join("icon.png"), encode_png_bytes(512)).expect("icon.png");
    write_multi_size_ico(&icons_dir.join("icon.ico"), &[16, 24, 32, 48, 64, 128, 256]);
}

fn main() {
    println!("cargo:rerun-if-changed=build.rs");
    generate_rounded_icons();
    tauri_build::build();
}