//! Explicit desktop renderer preferences. The game's values stand until chosen.

use serde::{Deserialize, Serialize};

#[derive(Clone, Copy, Debug, Default, Deserialize, Eq, PartialEq, Serialize)]
#[serde(default, deny_unknown_fields)]
pub(crate) struct DisplayPreferences {
    pub(crate) window_size: GameWindowSize,
    pub(crate) direct_draw_picture: DirectDrawPicture,
    pub(crate) glide_profile: GlideProfile,
    pub(crate) glide_vsync: DisplayOverride,
    pub(crate) glide_foreground_limit: GlideForegroundLimit,
    pub(crate) glide_background_limit: GlideBackgroundLimit,
    pub(crate) glide_fps_counter: DisplayOverride,
    pub(crate) direct_draw_frame_limit: DirectDrawFrameLimit,
}

impl DisplayPreferences {
    pub(crate) fn is_default(&self) -> bool {
        *self == Self::default()
    }

    pub(crate) fn has_glide_overrides(self) -> bool {
        !Self {
            direct_draw_frame_limit: DirectDrawFrameLimit::Game,
            direct_draw_picture: DirectDrawPicture::Game,
            ..self
        }
        .is_default()
    }

    pub(crate) fn has_direct_draw_geometry(self) -> bool {
        self.window_size != GameWindowSize::Game
            || self.direct_draw_picture != DirectDrawPicture::Game
    }
}

/// The renderer's native top-level window. Dimensions refer to its client
/// area in windowed mode, independently of the game's own framebuffer.
#[derive(Clone, Copy, Debug, Default, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum GameWindowSize {
    #[default]
    Game,
    Fullscreen,
    Window800x600,
    Window1068x600,
    Window1280x720,
    Window1600x900,
    Window1920x1080,
    Custom(WindowDimensions),
}

impl GameWindowSize {
    pub(crate) const fn window_dimensions(self) -> Option<(u16, u16)> {
        match self {
            Self::Game | Self::Fullscreen => None,
            Self::Window800x600 => Some((800, 600)),
            Self::Window1068x600 => Some((1068, 600)),
            Self::Window1280x720 => Some((1280, 720)),
            Self::Window1600x900 => Some((1600, 900)),
            Self::Window1920x1080 => Some((1920, 1080)),
            Self::Custom(dimensions) => Some(dimensions.pixels()),
        }
    }
}

#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(try_from = "(u16, u16)", into = "(u16, u16)")]
pub(crate) struct WindowDimensions(u16, u16);

impl WindowDimensions {
    pub(crate) const WIDTH: std::ops::RangeInclusive<u16> = 800..=7680;
    pub(crate) const HEIGHT: std::ops::RangeInclusive<u16> = 600..=4320;

    pub(crate) const fn pixels(self) -> (u16, u16) {
        (self.0, self.1)
    }
}

impl TryFrom<(u16, u16)> for WindowDimensions {
    type Error = &'static str;

    fn try_from((width, height): (u16, u16)) -> Result<Self, Self::Error> {
        if Self::WIDTH.contains(&width) && Self::HEIGHT.contains(&height) {
            Ok(Self(width, height))
        } else {
            Err("window-size-out-of-range")
        }
    }
}

impl From<WindowDimensions> for (u16, u16) {
    fn from(dimensions: WindowDimensions) -> Self {
        dimensions.pixels()
    }
}

/// cnc-ddraw's scaling inside the game window.
#[derive(Clone, Copy, Debug, Default, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum DirectDrawPicture {
    #[default]
    Game,
    Fit,
    Stretch,
    Integer,
}

impl DirectDrawPicture {
    /// `maintas` and `boxing`. Both need cnc-ddraw's `handlemouse`.
    pub(crate) const fn sizing(self) -> Option<(bool, bool)> {
        match self {
            Self::Game => None,
            Self::Fit => Some((true, false)),
            Self::Stretch => Some((false, false)),
            Self::Integer => Some((true, true)),
        }
    }
}

#[derive(Clone, Copy, Debug, Default, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum GlideProfile {
    #[default]
    Game,
    Quality,
    Performance,
}

#[derive(Clone, Copy, Debug, Default, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum DisplayOverride {
    #[default]
    Game,
    On,
    Off,
}

impl DisplayOverride {
    pub(crate) const fn value(self) -> Option<bool> {
        match self {
            Self::Game => None,
            Self::On => Some(true),
            Self::Off => Some(false),
        }
    }
}

/// The D2GL foreground cap takes effect when its V-Sync is off.
#[derive(Clone, Copy, Debug, Default, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum GlideForegroundLimit {
    #[default]
    Game,
    Off,
    Fps25,
    Fps30,
    Fps45,
    Fps60,
    Fps90,
    Fps120,
    Fps144,
    Fps165,
    Fps240,
}

impl GlideForegroundLimit {
    pub(crate) const fn frames(self) -> Option<u16> {
        match self {
            Self::Game => None,
            Self::Off => Some(0),
            Self::Fps25 => Some(25),
            Self::Fps30 => Some(30),
            Self::Fps45 => Some(45),
            Self::Fps60 => Some(60),
            Self::Fps90 => Some(90),
            Self::Fps120 => Some(120),
            Self::Fps144 => Some(144),
            Self::Fps165 => Some(165),
            Self::Fps240 => Some(240),
        }
    }
}

#[derive(Clone, Copy, Debug, Default, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum GlideBackgroundLimit {
    #[default]
    Game,
    Off,
    Fps25,
    Fps30,
    Fps45,
    Fps60,
}

impl GlideBackgroundLimit {
    pub(crate) const fn frames(self) -> Option<u16> {
        match self {
            Self::Game => None,
            Self::Off => Some(0),
            Self::Fps25 => Some(25),
            Self::Fps30 => Some(30),
            Self::Fps45 => Some(45),
            Self::Fps60 => Some(60),
        }
    }
}

/// cnc-ddraw uses one cap for rendering, independently of its game tick rate.
#[derive(Clone, Copy, Debug, Default, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum DirectDrawFrameLimit {
    #[default]
    Game,
    Off,
    DisplayRefresh,
    Fps25,
    Fps30,
    Fps45,
    Fps60,
    Fps90,
    Fps120,
    Fps144,
    Fps165,
    Fps240,
}

impl DirectDrawFrameLimit {
    pub(crate) const fn frames(self) -> Option<i16> {
        match self {
            Self::Game => None,
            Self::Off => Some(0),
            Self::DisplayRefresh => Some(-1),
            Self::Fps25 => Some(25),
            Self::Fps30 => Some(30),
            Self::Fps45 => Some(45),
            Self::Fps60 => Some(60),
            Self::Fps90 => Some(90),
            Self::Fps120 => Some(120),
            Self::Fps144 => Some(144),
            Self::Fps165 => Some(165),
            Self::Fps240 => Some(240),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn custom_window_size_round_trips_and_rejects_unsupported_dimensions() {
        let custom = GameWindowSize::Custom(WindowDimensions::try_from((1234, 676)).unwrap());
        assert_eq!(
            serde_json::to_string(&custom).unwrap(),
            r#"{"custom":[1234,676]}"#
        );
        assert_eq!(
            serde_json::from_str::<GameWindowSize>(r#"{"custom":[1234,676]}"#).unwrap(),
            custom
        );
        assert!(serde_json::from_str::<GameWindowSize>(r#"{"custom":[1234,599]}"#).is_err());
        assert!(serde_json::from_str::<GameWindowSize>(r#"{"custom":[7681,676]}"#).is_err());
        let fixed = serde_json::from_str::<GameWindowSize>(r#""window1280x720""#).unwrap();
        assert_eq!(fixed.window_dimensions(), Some((1280, 720)));
    }
}
