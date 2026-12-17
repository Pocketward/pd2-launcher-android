//! The host identifies the running product before starting any services.

use std::sync::OnceLock;

pub(crate) static PRODUCT: Product = Product::new();

pub(crate) struct Product(OnceLock<(String, Platform)>);

#[derive(Debug)]
pub(crate) enum Platform {
    Linux,
    Android,
}

impl Product {
    pub(crate) const fn new() -> Self {
        Self(OnceLock::new())
    }

    pub(crate) fn set(&self, version: String, platform: Platform) {
        self.0
            .set((version, platform))
            .expect("product already set");
    }

    pub(crate) fn version(&self) -> &str {
        self.0.get().map_or("development", |(version, _)| version)
    }

    pub(crate) fn user_agent(&self) -> String {
        let platform = match self.0.get() {
            Some((_, Platform::Linux)) => "linux",
            Some((_, Platform::Android)) => "android",
            None => "development",
        };
        format!("pd2-launcher/{} {platform}", self.version())
    }
}

/// Called once at desktop process startup, before entering the engine.
#[cfg(feature = "desktop-nsh")]
pub fn set_desktop_version(version: &str) {
    PRODUCT.set(version.to_owned(), Platform::Linux);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn user_agent_names_the_host_and_its_version() {
        let desktop = Product::new();
        desktop.set("1.2.3".into(), Platform::Linux);
        assert_eq!(desktop.version(), "1.2.3");
        assert_eq!(desktop.user_agent(), "pd2-launcher/1.2.3 linux");

        let app = Product::new();
        app.set("4.5.6-beta.7".into(), Platform::Android);
        assert_eq!(app.version(), "4.5.6-beta.7");
        assert_eq!(app.user_agent(), "pd2-launcher/4.5.6-beta.7 android");
    }
}
