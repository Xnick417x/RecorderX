//! Recording filename template expansion and sanitization ported from `RecordingSession.java`.
//!
//! Ensures safe filenames with `{timestamp}` substitution and `.mp4` suffix.

pub const DEFAULT_TEMPLATE: &str = "RecorderX_{timestamp}";

/// Sanitizes a user naming template to `[a-zA-Z0-9_\-{}, ]`, falls back to
/// `RecorderX_{timestamp}` if empty, substitutes `{timestamp}`, and appends `.mp4`.
pub fn format_recording_filename(raw_template: &str, timestamp: &str) -> String {
    let mut sanitized = String::with_capacity(raw_template.len());
    for ch in raw_template.chars() {
        if ch.is_ascii_alphanumeric()
            || matches!(ch, '_' | '-' | '{' | '}' | ',' | ' ')
        {
            sanitized.push(ch);
        }
    }
    let trimmed = sanitized.trim();
    let template = if trimmed.is_empty() {
        DEFAULT_TEMPLATE
    } else {
        trimmed
    };
    let mut out = template.replace("{timestamp}", timestamp);
    if !out.to_ascii_lowercase().ends_with(".mp4") {
        out.push_str(".mp4");
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn default_template_and_sanitization() {
        assert_eq!(
            format_recording_filename("", "20261218_120000"),
            "RecorderX_20261218_120000.mp4"
        );
        assert_eq!(
            format_recording_filename("   ///:::*?   ", "20261218_120000"),
            "RecorderX_20261218_120000.mp4"
        );
        assert_eq!(
            format_recording_filename("Clip_{timestamp} - HDR!", "20261218_120000"),
            "Clip_20261218_120000 - HDR.mp4"
        );
    }

    #[test]
    fn preserves_custom_template_without_placeholder() {
        assert_eq!(
            format_recording_filename("MyGame_Clip", "20261218_120000"),
            "MyGame_Clip.mp4"
        );
    }
}
