"""web/static/app.js в работе: сценарии гоняются в node на заглушке DOM.

Харнесс (tests/fixtures/web_frontend_harness.js) исполняет настоящие app.js и
список провайдеров из index.html и возвращает наблюдения JSON-ом. Без node
тесты пропускаются — текстовые проверки фронтенда остаются в
test_web_app_persistence.py.
"""
import json
import shutil
import subprocess
from pathlib import Path

import pytest

from src.services import cli_tools

ROOT = Path(__file__).resolve().parent.parent
HARNESS = ROOT / "tests" / "fixtures" / "web_frontend_harness.js"
STATIC = ROOT / "web" / "static"
NODE = shutil.which("node") or ""

pytestmark = pytest.mark.skipif(not NODE, reason="нужен node")


def _scenario(name: str) -> dict:
    # node пишет UTF-8; text=True на Windows декодирует в кодировке системы (cp1252),
    # а ошибка декодирования в потоке communicate оставляет stdout равным None.
    proc = subprocess.run([NODE, str(HARNESS), str(STATIC), name], capture_output=True, encoding="utf-8", timeout=60)
    assert proc.returncode == 0, proc.stderr
    return json.loads(proc.stdout)


def test_tiny_language_search_filters_native_names_and_codes_and_rejects_unknown():
    assert _scenario("tiny_languages") == [["de", True]] * 3 + [["auto", True], ["auto", False]]


def test_asr_model_options_include_new_models_and_keep_server_default():
    result = _scenario("asr_models")
    assert {"v4_rnnt", "multilingual_v2_rnnt"} <= set(result["fallback"])
    assert result["options"] == ["v4_rnnt", "multilingual_v2_rnnt", "future_model"]
    assert result["selected"] == "v4_rnnt"


def test_relogin_does_not_duplicate_handlers_and_logout_closes_stream():
    result = _scenario("relogin")
    # Один клик «Запустить» — одна загрузка, даже после выхода и повторного входа без перезагрузки
    assert result["startListeners"] == 1
    assert result["uploads"] == 1
    # Выход закрывает SSE и не переподключает его к 401
    assert result["streamsAfterLogout"] == 0
    assert result["reconnectsAfterLogout"] == 0
    assert result["openStreamsAfterLogin"] == 1


def test_provider_options_keep_canonical_values():
    result = _scenario("provider_values")
    canonical = cli_tools.canonical_provider_names()
    assert [o["value"] for o in result["ru"]] == canonical
    assert [o["value"] for o in result["en"]] == canonical
    # Подпись «Другое»/«Other» — только у последнего пункта; oh-my-pi остаётся собой
    assert result["ru"][-1]["text"] == "Другое"
    assert result["en"][-1]["text"] == "Other"
    assert "oh-my-pi" in result["ru"][5]["text"] and "18.2" in result["ru"][5]["text"]
    assert result["sentProvider"] == "oh-my-pi"


def test_progress_snapshot_is_a_baseline_and_results_reload_is_debounced():
    result = _scenario("sse_baseline")
    # История при подключении не превращается в «Готово»/«Ошибка» и не дёргает /api/tasks
    assert result["afterSnapshot"] == {"logs": 0, "taskFetches": 0}
    lines = "\n".join(result["afterDelta"]["lines"])
    assert "Готово: new1.wav" in lines and "Готово: new2.wav" in lines
    assert "new3.wav — oops" in lines
    assert "line" in lines
    assert "old.wav" not in lines and "bad.wav" not in lines
    # Два завершения в одном окне — один запрос списка результатов
    assert result["afterDelta"]["taskFetches"] == 1
    # Переподключение начинается со снимка и ничего не повторяет в журнале
    assert result["newStreamOnReconnect"] is True
    assert result["replayedLines"] == 0


def test_cli_fields_follow_server_policy():
    result = _scenario("server_cli_policy")
    assert result["locked"] == [True, True, True, True]
    assert result["unlocked"] is True
    assert result["apiKeyEditable"] is True


def test_tool_statuses_are_escaped():
    html = "".join(_scenario("tools_escaped")["html"])
    assert "<img" not in html and "<b>" not in html
    assert "&lt;img" in html


def test_llm_prompts_come_from_the_server():
    """app.js затирал промпты сервера своими урезанными строками, и форма слала их."""
    result = _scenario("llm_prompts")
    assert result["filled"] == {"summary": "SERVER summary prompt", "tasks": "SERVER tasks prompt"}
    assert result["sentSummary"] == "SERVER summary prompt"
    assert "Ты аналитик" not in (STATIC / "app.js").read_text(encoding="utf-8")


def test_llm_prompts_unavailable_leaves_fields_for_the_server_default():
    result = _scenario("llm_prompts_unavailable")
    assert result == {"summary": "", "tasks": "", "llmListeners": 1}


def _timeline_scenario(script: str) -> dict:
    process = subprocess.run([NODE, "-e", "require(process.argv[1]);\n" + script, str(STATIC / "timeline.js")],
                             capture_output=True, encoding="utf-8", timeout=10, check=True)
    return json.loads(process.stdout)


def test_partial_word_times_expand_only_for_untimed_lexical_text():
    result = _timeline_scenario(r"""
        const t = new ResultTimeline([
            {start: 0.2, end: 6.8, text: 'Есть — пропуск, тут.', words: [
                {text: 'есть', start: 0.4, end: 2}, {text: 'тут', start: 4.7, end: 6.4}
            ]},
            {start: 7, end: 8, text: 'Да, да.'}
        ], '');
        function select(s) {
            const from = t.text.indexOf(s);
            return t.interval(from, from + s.length, 8);
        }
        console.log(JSON.stringify({
            first: select('Есть'), last: select(', тут'), missing: select('опус'),
            mixed: select('сть — проп'), middle: select('Есть — пропуск, тут.'),
            jump: t.atCaret(t.text.indexOf('пропуск')).start,
            timed: t.atCaret(t.text.indexOf('тут')).start,
            dash: select(' — '), comma: select(', '), period: select('.'), spaces: select(' '),
            segmentGap: t.interval(t.text.lastIndexOf(','), t.text.lastIndexOf(',') + 2, 8),
        }));
    """)
    whole = {"start": 200, "end": 6800}
    assert result == {
        "first": {"start": 400, "end": 2000}, "last": {"start": 4700, "end": 6400},
        "missing": whole, "mixed": whole, "middle": whole, "jump": 0.2, "timed": 4.7,
        "dash": None, "comma": None, "period": None, "spaces": None, "segmentGap": None,
    }


def test_word_selection_tracks_edits_and_untimed_words_use_the_segment():
    result = _timeline_scenario(r"""
        const t = new ResultTimeline([
            {start: 0, end: 2, text: 'Добрый — день.', speaker: 'А', words: [
                {text: 'Добрый', start: 0.12, end: 0.88}, {text: 'день.', start: 1.07, end: 1.8}
            ]},
            {start: 3, end: 4.5, text: 'Очень рад.'},
            {start: 3.2, end: 3.8, text: 'Ага.'}
        ], '');
        t.edit(t.text.replace('Добрый', 'Хороший'));
        const word = t.text.indexOf('день');
        const segment = t.text.indexOf('рад');
        const cue = t.atTime(1.3);
        console.log(JSON.stringify({
            word: t.text.slice(cue.from, cue.to),
            start: t.atCaret(word + 1).start,
            selection: t.interval(word, word + 4, 5),
            mixed: t.interval(word + 2, segment + 1, 5),
            fallback: t.interval(segment, segment + 3, 4),
            silent: t.atTime(2.5),
            gap: t.interval(word + 5, word + 7, 5),
            overlap: t.interval(segment, t.text.length, 5),
            resumed: t.atTime(3.9).start,
        }));
    """)
    assert result == {
        "word": "день.", "start": 1.07, "selection": {"start": 1070, "end": 1800},
        "mixed": {"start": 1070, "end": 4500}, "fallback": {"start": 3000, "end": 4000},
        "silent": None, "gap": None, "overlap": {"start": 3000, "end": 4500}, "resumed": 3,
    }


def test_http_errors_are_reported():
    result = _scenario("error_paths")
    assert "Задача не найдена" in result["preview"]
    assert any("Нельзя удалить" in message for message in result["deleteAlerts"])
    assert not any("Задача удалена" in line for line in result["deleteLines"])
    assert "502" in result["llmStatus"]
    assert "JSON" not in result["llmStatus"]
