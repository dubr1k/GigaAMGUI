//! Языки TinyASR и независимая проверка уверенности TinyLID.
include!("tiny_languages.rs");

pub(crate) const MODEL_ID: &str = "tinyasr-en-ru-uk";

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub(crate) enum Language {
    #[default]
    Auto,
    Ru,
    En,
    Uk,
    Other(usize),
}

impl Language {
    pub(crate) fn parse(value: Option<&str>) -> Result<Self, String> {
        match value.unwrap_or("auto").trim().to_ascii_lowercase().as_str() {
            "auto" => Ok(Self::Auto),
            "ru" => Ok(Self::Ru),
            "en" => Ok(Self::En),
            "uk" => Ok(Self::Uk),
            value => TINY_LANGUAGES.iter()
                .position(|row| row.0 == value || row.1.eq_ignore_ascii_case(value))
                .map(Self::Other)
                .ok_or_else(|| format!("Неподдерживаемый язык TinyASR: {value}")),
        }
    }

    pub(crate) fn candidates(self) -> &'static [&'static str] {
        match self {
            Self::Auto => &["en", "ru", "uk"],
            Self::Ru => &["ru"],
            Self::En => &["en"],
            Self::Uk => &["uk"],
            Self::Other(_) => &[],
        }
    }

    pub(crate) fn file(self) -> &'static str {
        match self {
            Self::Other(i) => TINY_LANGUAGES[i].2,
            _ => "en-ru-uk.tzf",
        }
    }

    pub(crate) fn decoder(self) -> &'static str {
        match self {
            Self::Other(i) => TINY_LANGUAGES[i].1,
            Self::Auto => "ru",
            _ => self.code(),
        }
    }

    pub(crate) fn code(self) -> &'static str {
        match self {
            Self::Auto => "auto",
            Self::Other(i) => TINY_LANGUAGES[i].0,
            _ => self.candidates()[0],
        }
    }
}

pub(crate) fn confident_language<T: AsRef<str>>(
    languages: &[T],
    scores: &[f32],
) -> Option<Language> {
    if languages.len() != scores.len() || scores.iter().any(|p| !p.is_finite()) {
        return None;
    }
    let (i, score) = scores
        .iter()
        .copied()
        .enumerate()
        .max_by(|(_, a), (_, b)| a.total_cmp(b))?;
    let language = Language::parse(Some(languages[i].as_ref())).ok()?;
    (score >= 0.65 && matches!(language, Language::Ru | Language::Uk | Language::En)).then_some(language)
}

/// Полное окно можно исправить только если уверенный TinyLID и нативный
/// декодер там, где LID воздержался, согласуются.
pub(crate) fn unanimous_language(
    segments: impl Iterator<Item = Language>,
    estimates: &[Option<Language>],
) -> Option<Language> {
    let candidate = estimates.iter().flatten().next().copied()?;
    segments
        .zip(estimates.iter().copied())
        .all(|(native, estimate)| estimate.unwrap_or(native) == candidate)
        .then_some(candidate)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn language_selection_is_strict_and_defaults_to_auto() {
        assert_eq!(Language::parse(None).unwrap(), Language::Auto);
        assert_eq!(Language::parse(Some(" RU ")).unwrap().candidates(), &["ru"]);
        assert_eq!(Language::parse(Some("uk")).unwrap().candidates(), &["uk"]);
        assert_eq!(Language::parse(Some("en")).unwrap().candidates(), &["en"]);
        assert_eq!(Language::Auto.candidates(), &["en", "ru", "uk"]);
        assert_eq!(Language::parse(Some("de")).unwrap().file(), "fr-de.tzf");
        assert_eq!(Language::parse(Some("nb")).unwrap().decoder(), "no-Bokmål");
        assert!(Language::parse(Some("xx")).is_err());
    }

    #[test]
    fn uncertain_foreign_fragment_cannot_be_overwritten_by_its_neighbor() {
        assert_eq!(
            unanimous_language(
                [Language::Ru, Language::Uk].into_iter(),
                &[Some(Language::Ru), None]
            ),
            None
        );
        assert_eq!(
            unanimous_language(
                [Language::Uk, Language::Ru].into_iter(),
                &[Some(Language::Ru), None]
            ),
            Some(Language::Ru)
        );
        assert_eq!(
            unanimous_language(
                [Language::Ru, Language::Uk].into_iter(),
                &[Some(Language::Ru), Some(Language::Uk)]
            ),
            None
        );
    }

    #[test]
    fn lid_does_not_force_unsupported_or_uncertain_predictions() {
        assert_eq!(
            confident_language(&["ru", "uk", "other"], &[0.2, 0.7, 0.1]),
            Some(Language::Uk)
        );
        assert_eq!(
            confident_language(&["ru", "uk", "other"], &[0.2, 0.1, 0.7]),
            None
        );
        assert_eq!(confident_language(&["ru", "uk"], &[0.6, 0.4]), None);
        assert_eq!(confident_language(&["ru", "uk"], &[f32::NAN, 0.7]), None);
    }
}
