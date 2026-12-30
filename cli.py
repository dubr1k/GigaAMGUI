#!/usr/bin/env python3
"""
GigaAM Transcriber - CLI интерфейс
Продвинутый интерактивный командный интерфейс для транскрибации
"""

import functools
import os
import sys
import time

# Подавляем предупреждения
import warnings


def force_utf8_output() -> None:
    """Не даём Windows-консоли с cp1252 уронить Rich/Click на Unicode-символах."""
    for stream in (sys.stdout, sys.stderr):
        reconfigure = getattr(stream, "reconfigure", None)
        if callable(reconfigure):
            reconfigure(encoding="utf-8", errors="replace")


force_utf8_output()

if __name__ == "__main__":
    if sys.argv[1:] == ["--licenses"]:
        from src.model_licenses import license_notice

        print(license_notice(english=False))
        raise SystemExit(0)

    from src.services.updates.source import COMMANDS
    from src.services.updates.source import main as maintenance_main

    if len(sys.argv) > 1 and sys.argv[1] in COMMANDS:
        raise SystemExit(maintenance_main())
    if len(sys.argv) == 1 and sys.stdin.isatty():
        maintenance_main(["--startup"])

from src.data_paths import DATA_DIR_ENV, apply_data_dir, data_dir_from_argv, layout_for

# До config только фиксируем явный CLI root. Сам config сначала загрузит .env,
# затем разложит root по специализированным переменным до ML-импортов.
try:
    _early_data_dir = data_dir_from_argv(sys.argv)
    if _early_data_dir:
        os.environ[DATA_DIR_ENV] = str(layout_for(_early_data_dir).root)
except ValueError as exc:
    raise SystemExit(str(exc)) from exc

import click
import questionary
from questionary import Style
from rich.console import Console
from rich.panel import Panel
from rich.progress import (
    BarColumn,
    Progress,
    SpinnerColumn,
    TextColumn,
    TimeElapsedColumn,
    TimeRemainingColumn,
)

warnings.filterwarnings("ignore", category=UserWarning)

# Импорты из проекта
from src.cli_support import interactive as cli_interactive
from src.cli_support.ui import CLILogger, display_results, print_banner
from src.config import (
    ASR_BACKEND,
    AUDIO_PREPROCESSING_MODE,
    DIARIZATION_BACKEND,
    ONNX_PROVIDER,
    OUTPUT_FORMATS,
    STATS_FILE,
)
from src.core.asr.models import ASR_MODELS, tinyasr_language
from src.core.model_loader import ModelLoader
from src.core.progress import coerce_progress, stage_label
from src.core.runtime_options import ASR_BACKENDS, ONNX_PROVIDERS
from src.core.subtitles import SubtitleOptions
from src.services import transcription_service
from src.utils.audio_converter import ffmpeg_available
from src.utils.logger import setup_logger
from src.utils.output_naming import find_output_collisions
from src.utils.processing_stats import ProcessingStats
from src.utils.pyannote_patch import apply_pyannote_patch

# Применяем патч
apply_pyannote_patch()

# Инициализация
console = Console()


def _create_stats_manager() -> ProcessingStats:
    """Создать CLI-статистику в настроенном writable-каталоге."""
    return ProcessingStats(STATS_FILE)

# Стиль для questionary
custom_style = Style([
    ('qmark', 'fg:#673ab7 bold'),           # Вопросительный знак
    ('question', 'bold'),                    # Вопрос
    ('answer', 'fg:#f44336 bold'),          # Ответ
    ('pointer', 'fg:#673ab7 bold'),         # Указатель
    ('highlighted', 'fg:#673ab7 bold'),     # Выделенное
    ('selected', 'fg:#cc5454'),             # Выбранное
    ('separator', 'fg:#cc5454'),            # Разделитель
    ('instruction', ''),                     # Инструкция
    ('text', ''),                           # Текст
])


def process_files_with_progress(
    files: list[str],
    output_dir: str,
    model_loader: ModelLoader,
    stats_manager: ProcessingStats,
    logger: CLILogger,
    output_formats: list[str] | None = None,
    enable_diarization: bool = False,
    num_speakers: int | None = None,
    diarization_backend: str = DIARIZATION_BACKEND,
    audio_preprocessing_mode: str = AUDIO_PREPROCESSING_MODE,
    subtitle_options: SubtitleOptions | None = None,
    podcast: bool = False,
) -> list[dict]:
    """
    Обрабатывает файлы с отображением прогресса

    Args:
        files: список файлов
        output_dir: директория для результатов
        model_loader: загрузчик модели
        stats_manager: менеджер статистики
        logger: логгер
        output_formats: список форматов вывода (txt, md, srt, vtt, ...)
        enable_diarization: включить диаризацию спикеров
        num_speakers: количество спикеров (если известно)

    Returns:
        список результатов обработки
    """
    output_formats = output_formats or ['txt']
    collisions = [] if podcast else find_output_collisions(files, output_dir or None)
    if collisions:
        names = ", ".join(sorted(os.path.basename(path) for group in collisions for path in group))
        raise ValueError(f"Input files would overwrite the same output names: {names}")
    results = []

    with Progress(
        SpinnerColumn(),
        TextColumn("[progress.description]{task.description}"),
        BarColumn(),
        TextColumn("[progress.percentage]{task.percentage:>3.0f}%"),
        TimeElapsedColumn(),
        TimeRemainingColumn(),
        console=console
    ) as progress:

        # Общий прогресс
        main_task = progress.add_task(
            "[cyan]Обработка файлов...",
            total=len(files)
        )

        # Текущий файл
        current_task = progress.add_task(
            f"[green]{stage_label('preparing')}",
            total=100
        )

        batch_state = {"completed": 0.0}
        for filepath in (files[:1] if podcast else files):
            filename = os.path.basename(filepath)
            batch_state["track"] = filename
            current_file_progress = 0.0
            progress.update(
                current_task,
                description=f"[green]{filename}",
                completed=0
            )
            def start_track(index, path):
                nonlocal current_file_progress
                current_file_progress = 0.0
                batch_state["track"] = os.path.basename(path)
                batch_state["completed"] = index

            def _normalize_progress_event(event_or_stage, prog=None):
                nonlocal current_file_progress
                snapshot = coerce_progress(event_or_stage, prog)
                # Без доли файла полоса стоит на месте, а не падает в ноль
                file_progress = current_file_progress if snapshot.file_progress is None else snapshot.file_progress
                current_file_progress = max(current_file_progress, file_progress)
                progress.update(
                    current_task,
                    description=f"[green]{batch_state['track']} — {stage_label(snapshot.stage or 'preparing')}",
                    completed=int(file_progress * 100),
                    # Неопределённая стадия (диаризация, конвертация без длительности) — спиннер
                    total=None if snapshot.indeterminate else 100,
                )
                progress.update(
                    main_task,
                    completed=int((batch_state["completed"] + current_file_progress) / len(files) * 100),
                )

            # Процессор
            processor = transcription_service.build_processor(
                model_loader,
                stats_manager,
                logger=lambda msg: logger.debug(msg),
                progress_callback=_normalize_progress_event,
            )

            # Обработка
            process_kwargs = {
                "filepath": filepath,
                "output_dir": output_dir,
                "file_index": len(results),
                "total_files": len(files),
                "enable_diarization": enable_diarization,
                "diarization_backend": diarization_backend,
                "audio_preprocessing_mode": audio_preprocessing_mode,
                "num_speakers": num_speakers,
                "output_formats": output_formats,
            }
            if subtitle_options is not None:
                process_kwargs["subtitle_options"] = subtitle_options
            if podcast:
                result = processor.process_podcast(
                    files, output_dir, output_formats=output_formats, on_track=start_track,
                    audio_preprocessing_mode=audio_preprocessing_mode, subtitle_options=subtitle_options,
                )
            else:
                result = processor.process_file(**process_kwargs)

            results.append(result)
            batch_state["completed"] += 1.0 if result['success'] else current_file_progress

            # Сохраняем статистику
            if result['success'] and result['media_duration'] > 0:
                stats_manager.add_processing_record(
                    file_path=result.get('file_path', filepath),
                    file_size=result['file_size'],
                    duration=result['media_duration'],
                    conversion_time=result.get('conversion_time', 0),
                    transcription_time=result.get('transcription_time', 0),
                    success=result['success'],
                )

    return results


EXIT_FAILED = 1         # хотя бы один файл не обработан
EXIT_INTERRUPTED = 130  # Ctrl-C: 128 + SIGINT, как у shell


def _interrupt_exit_code(func):
    """Ctrl-C в любой момент работы команды — сообщение и код 130.

    Без этого KeyboardInterrupt ловит сам click (standalone_mode): печатает
    «Aborted!» и выходит с 1, неотличимо от провала обработки; обработчик в
    `__main__` до исключения так и не доходил.
    """
    @functools.wraps(func)
    def wrapper(*args, **kwargs):
        try:
            return func(*args, **kwargs)
        except KeyboardInterrupt:
            console.print("\n\n[yellow]⚠ Обработка прервана пользователем[/yellow]")
            sys.exit(EXIT_INTERRUPTED)
    return wrapper


@click.command()
@click.option(
    "--data-dir",
    type=click.Path(file_okay=False, path_type=str),
    help="Единая папка runtime и моделей (также GIGAAM_DATA_DIR)",
)
@click.option(
    '--files', '-f',
    multiple=True,
    type=click.Path(exists=True),
    help='Пути к файлам для обработки'
)
@click.option(
    '--directory', '-d',
    type=click.Path(exists=True, file_okay=False, dir_okay=True),
    help='Директория с файлами для обработки'
)
@click.option(
    '--output', '-o',
    type=click.Path(file_okay=False, dir_okay=True),
    help='Директория для сохранения результатов'
)
@click.option(
    '--interactive/--no-interactive', '-i/-n',
    default=True,
    help='Интерактивный режим (по умолчанию: включен)'
)
@click.option(
    '--verbose', '-v',
    is_flag=True,
    help='Подробный вывод'
)
@click.option(
    '--format', '-F', 'formats',
    multiple=True,
    type=click.Choice(list(OUTPUT_FORMATS.keys())),
    help=('Форматы вывода (можно несколько). По умолчанию: txt. '
          'Доступно: ' + ', '.join(OUTPUT_FORMATS.keys()))
)
@click.option(
    '--backend',
    type=click.Choice(ASR_BACKENDS),
    default=None,
    help='Режим ASR backend: auto/mlx/onnx/pytorch (по умолчанию берется из ASR_BACKEND)',
)
@click.option(
    '--model',
    type=click.Choice(list(ASR_MODELS)),
    default=None,
    help='Модель ASR (по умолчанию берется из ASR_MODEL)',
)
@click.option("--language", type=tinyasr_language, default=None,
              help="Код языка TinyASR, например de, fr, ja. Автоматически: ru/en/uk.")
@click.option(
    '--onnx-provider',
    type=click.Choice(ONNX_PROVIDERS),
    default=None,
    help='ONNX Runtime execution provider (по умолчанию берется из ONNX_PROVIDER)',
)
@click.option('--podcast', is_flag=True, help='Подкаст или интервью: синхронные файлы по одному на спикера')
@click.option(
    '--diarize/--no-diarize',
    default=False,
    help='Включить диаризацию спикеров (по умолчанию: выключено)'
)
@click.option(
    '--diarization-backend',
    type=click.Choice(["pyannote", "pyannote-community", "pyannote-3.1", "sortformer", "onnx"]),
    default=DIARIZATION_BACKEND,
    show_default=True,
    help='Движок диаризации: Community-1, Pyannote 3.1, ONNX или NVIDIA Sortformer v2.1 (pyannote — алиас Community-1)',
)
@click.option(
    '--speakers', '-s',
    type=click.IntRange(min=1),
    default=None,
    help='Количество спикеров для диаризации (если известно)'
)
@click.option(
    '--audio-preprocessing',
    type=click.Choice(["off", "auto", "light", "denoise"]),
    default=AUDIO_PREPROCESSING_MODE,
    show_default=True,
    help='Интеллектуальная подготовка аудио перед распознаванием',
)
@click.option(
    '--subtitle-sentence-split/--no-subtitle-sentence-split',
    default=True,
    show_default=True,
    help='Разбивать SRT/VTT по границам предложений',
)
@click.option(
    '--subtitle-max-lines', '--max-line-count', '--max_line_count',
    type=click.IntRange(min=1, max=4),
    default=2,
    show_default=True,
    help='Максимум строк в одном блоке SRT/VTT',
)
@click.option(
    '--subtitle-max-width', '--max-line-width', '--max_line_width',
    type=click.IntRange(min=20, max=100),
    default=64,
    show_default=True,
    help='Максимум символов в строке SRT/VTT',
)
@_interrupt_exit_code
def main(
    data_dir, files, directory, output, interactive, verbose, formats, backend, model, onnx_provider, language,
    diarize, diarization_backend, speakers, audio_preprocessing, podcast,
    subtitle_sentence_split, subtitle_max_lines, subtitle_max_width,
):
    """
    GigaAM Transcriber - CLI

    Продвинутая транскрибация аудио и видео файлов на русском языке.

    Примеры использования:

    \b
    # Интерактивный режим
    python cli.py

    \b
    # Проверить GitHub и получить подписанный архив исходников
    python cli.py --check-update
    python cli.py --download-update

    \b
    # Показать авторов моделей и лицензии
    python cli.py --licenses

    \b
    # Посмотреть модели, выбрать папку, скачать по идентификатору
    python cli.py --models
    python cli.py --model-dir ~/models
    python cli.py --download-model onnx:v4_rnnt

    \b
    # Обработать конкретные файлы
    python cli.py -f audio1.mp3 -f audio2.wav -o /path/to/output

    \b
    # Обработать все файлы в директории
    python cli.py -d /path/to/directory -o /path/to/output

    \b
    # Неинтерактивный режим с подробным выводом
    python cli.py -d /path/to/dir -n -v
    """
    if data_dir:
        apply_data_dir(data_dir, force_specialized=True)

    # Баннер
    print_banner(console)

    # Инициализация логгера
    logger = CLILogger(console, verbose=verbose)

    # Сохранённые команды с прежним именем используют Community-1.
    from src.core.diarization.names import normalize_diarization_backend

    diarization_backend = normalize_diarization_backend(diarization_backend)
    if diarize and diarization_backend == "sortformer" and speakers is not None:
        raise click.UsageError(
            "NVIDIA Sortformer определяет число спикеров автоматически; не используйте --speakers"
        )

    # Предполётная проверка ffmpeg/ffprobe
    if not ffmpeg_available():
        console.print(Panel(
            "[bold red]⚠ ОШИБКА: ffmpeg/ffprobe не найдены в PATH![/bold red]\n\n"
            "Они нужны для конвертации и определения длительности медиа.\n"
            "Установите ffmpeg и убедитесь, что он доступен в PATH.",
            title="❌ Требуется ffmpeg",
            border_style="red"
        ))
        sys.exit(1)

    # Определяем список файлов
    file_list = []

    if directory:
        # Из директории
        file_list = cli_interactive.get_supported_files(directory)
        logger.info(f"Найдено {len(file_list)} файлов в директории: {directory}")
    elif files:
        # Из аргументов
        file_list = list(files)
        logger.info(f"Указано файлов: {len(file_list)}")
    elif interactive:
        # Интерактивный выбор
        logger.info("Интерактивный режим выбора файлов")
        file_list = cli_interactive.select_files_interactive(console, custom_style)
    else:
        logger.error("Не указаны файлы для обработки!")
        logger.info("Используйте --help для справки")
        sys.exit(1)

    if podcast and (diarize or speakers is not None or len(file_list) < 2):
        raise click.UsageError("--podcast: укажите не менее двух файлов без --diarize и --speakers")
    if not file_list:
        logger.warning("Нет файлов для обработки")
        sys.exit(0)

    # Определяем директорию вывода
    if output:
        output_dir = output
    elif interactive and not output:
        default_dir = os.path.dirname(file_list[0]) if file_list else None
        output_dir = cli_interactive.select_output_directory(default_dir, custom_style)
    else:
        output_dir = os.path.dirname(file_list[0]) if file_list else os.getcwd()

    logger.info(f"Результаты будут сохранены в: {output_dir}")

    collisions = [] if podcast else find_output_collisions(file_list, output_dir or None)
    if collisions:
        names = ", ".join(sorted(os.path.basename(path) for group in collisions for path in group))
        logger.error(f"Файлы перезапишут одинаковые результаты: {names}")
        sys.exit(2)

    # Настройка логирования в файл
    file_logger = setup_logger()
    logger.set_file_logger(file_logger)

    # Инициализация компонентов
    logger.info("Загрузка модели GigaAM-v3...")

    with console.status("[bold cyan]Загрузка модели...", spinner="dots"):
        model_loader = ModelLoader(
            requested_backend=backend or ASR_BACKEND,
            model_name=model,
            model_revision=model,
            onnx_provider=onnx_provider or ONNX_PROVIDER,
            asr_language=language,
        )
        load_messages: list[str] = []

        def _loader_log(msg):
            load_messages.append(str(msg))
            logger.debug(msg)

        success = model_loader.load_model(logger=_loader_log)

    if not success:
        # Причина (нет весов в офлайн-кэше, недоступен провайдер…) раньше была
        # видна только с -v: без него оставалась одна общая фраза.
        reasons = [message for message in load_messages if message.startswith("Не удалось")]
        for message in reasons or load_messages[-1:]:
            logger.error(message)
        logger.error("Не удалось загрузить модель!")
        sys.exit(1)

    logger.success("Модель успешно загружена")

    # Менеджер статистики
    stats_manager = _create_stats_manager()

    # Подтверждение перед обработкой
    if interactive:
        console.print("\n")
        confirmed = questionary.confirm(
            f"Начать обработку {len(file_list)} файлов?",
            default=True,
            style=custom_style
        ).ask()
        if confirmed is None:  # questionary сам ловит Ctrl-C и возвращает None
            raise KeyboardInterrupt
        if not confirmed:
            logger.warning("Обработка отменена пользователем")
            sys.exit(0)

    console.print("\n")
    logger.info("Начало обработки...")

    # Обработка файлов
    start_time = time.time()
    results = process_files_with_progress(
        files=file_list,
        output_dir=output_dir,
        model_loader=model_loader,
        stats_manager=stats_manager,
        logger=logger,
        output_formats=list(formats) if formats else ['txt'],
        podcast=podcast,
        enable_diarization=diarize,
        diarization_backend=diarization_backend,
        audio_preprocessing_mode=audio_preprocessing,
        num_speakers=speakers,
        subtitle_options=SubtitleOptions(
            sentence_split=subtitle_sentence_split,
            max_line_count=subtitle_max_lines,
            max_line_width=subtitle_max_width,
        ),
    )
    total_time = time.time() - start_time

    # Отображение результатов
    display_results(console, results)

    # Финальное сообщение
    success_count = sum(1 for r in results if r['success'])

    if success_count == len(results):
        logger.success(f"Все файлы успешно обработаны за {total_time:.1f}с!")
    elif success_count > 0:
        logger.warning(f"Обработано {success_count}/{len(results)} файлов за {total_time:.1f}с")
    else:
        logger.error("Не удалось обработать ни одного файла")

    logger.info(f"Результаты сохранены в: {output_dir}")
    if success_count < len(results):
        sys.exit(EXIT_FAILED)


if __name__ == "__main__":
    try:
        main()
    except Exception as e:
        console.print(f"\n\n[red]❌ Критическая ошибка: {str(e)}[/red]")
        import traceback
        traceback.print_exc()
        sys.exit(1)
