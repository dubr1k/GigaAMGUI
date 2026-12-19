"""Model credits shared by the Python front ends, without loading ASR."""

LICENSES_URL = "https://github.com/dubr1k/GigaAMGUI/tree/main/licenses"
DISTRIBUTION_URL = "https://github.com/dubr1k/GigaAMGUI/blob/main/licenses/TinyASR-distribution.md"


def model_credits(*, english: bool) -> tuple[str, ...]:
    return (
        "SaluteDevices / GigaAM — MIT (model code)" if english else "SaluteDevices / GigaAM — MIT (код модели)",
        "TinyASR — GPL-3.0-or-later · TinyLID — GPL-3.0",
        "TinyASR and TinyLID by dkaraush and contributors. TinyLID identifies the language."
        if english else "TinyASR и TinyLID разработали dkaraush и соавторы. TinyLID определяет язык.",
        "GigaAM GUI source: MIT. Builds including TinyASR or TinyLID: GPLv3."
        if english else "Исходный код GigaAM GUI — MIT. Сборки с TinyASR или TinyLID — GPLv3.",
    )


def license_notice(*, english: bool = True) -> str:
    return "\n\n".join((*model_credits(english=english), LICENSES_URL, DISTRIBUTION_URL))
