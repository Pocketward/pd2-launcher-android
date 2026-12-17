use serde::{Deserialize, Serialize};

/// Preferences applied by the portable launcher to its own sessions.
#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(default)]
pub(crate) struct SessionPreferences {
    pub(crate) detailed_logging: bool,
    pub(crate) notify: bool,
    pub(crate) inhibit_sleep: bool,
}

impl Default for SessionPreferences {
    fn default() -> Self {
        Self {
            detailed_logging: false,
            notify: true,
            inhibit_sleep: true,
        }
    }
}

impl SessionPreferences {
    pub(crate) fn is_default(&self) -> bool {
        *self == Self::default()
    }

    pub(crate) fn change(mut self, setting: SessionPreference, enabled: bool) -> Self {
        match setting {
            SessionPreference::DetailedLogging => self.detailed_logging = enabled,
            SessionPreference::Notify => self.notify = enabled,
            SessionPreference::InhibitSleep => self.inhibit_sleep = enabled,
        }
        self
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum SessionPreference {
    DetailedLogging,
    Notify,
    InhibitSleep,
}
