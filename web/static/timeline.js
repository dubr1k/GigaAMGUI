// Смещения в UTF-16, как у textarea.selectionStart/End. Время — секунды исходной записи.
globalThis.ResultTimeline = class {
    constructor(segments, fallback) {
        this.cues = [];
        let text = '';
        for (const segment of segments) {
            if (text) text += '\n\n';
            if (segment.speaker) text += `${segment.speaker}: `;
            const base = text.length;
            text += segment.text;
            if (!this.appendWords(segment, base)) {
                this.cues.push({ from: base, to: text.length, start: segment.start, end: segment.end });
            }
        }
        this.original = this.text = text || fallback;
        this.dirty = false;
        this.indexTime();
    }

    appendWords(segment, base) {
        const words = segment.words?.filter(w => w.end > w.start && /[\p{L}\p{N}]/u.test(w.text));
        if (!words?.length) return false;
        const key = s => s.toLowerCase().replace(/ё/g, 'е').replace(/[^\p{L}\p{N}]/gu, '');
        const first = this.cues.length;
        let next = 0;
        let gap = null;
        for (const part of segment.text.matchAll(/\S+/gu)) {
            const token = key(part[0]);
            if (!token) continue;
            const from = base + part.index;
            const to = from + part[0].length;
            const word = words[next];
            if (word && token === key(word.text)) {
                if (gap) gap.end = word.start;
                gap = null;
                this.cues.push({ from, to, start: word.start, end: word.end });
                ++next;
            } else if (gap) {
                gap.to = to;
            } else {
                // Подсветка пропуска ограничена соседними точными метками. Для
                // перехода и выделения не придумываем время: берём всю реплику.
                gap = { from, to, start: next ? words[next - 1].end : segment.start, end: segment.end,
                    fallback: { start: segment.start, end: segment.end } };
                this.cues.push(gap);
            }
        }
        if (next === words.length) return true;
        // Например, нормализация чисел изменила саму последовательность слов.
        this.cues.length = first;
        return false;
    }

    indexTime() {
        // Параллельные реплики могут идти не строго в порядке начала.
        this.byTime = this.cues.some((c, i) => i && c.start < this.cues[i - 1].start)
            ? [...this.cues].sort((a, b) => a.start - b.start) : this.cues;
        // Индекс нужен только при вложенных интервалах двух говорящих.
        this.maxEnd = null;
        if (this.byTime.some((c, i) => i && c.end < this.byTime[i - 1].end)) {
            let end = 0;
            this.maxEnd = this.byTime.map(c => (end = Math.max(end, c.end)));
        }
        this.complexSpan = this.byTime !== this.cues || !!this.maxEnd || this.cues.some(c => c.fallback);
    }

    // Первый элемент, у которого поле больше value.
    upperBound(cues, field, value) {
        let left = 0;
        let right = cues.length;
        while (left < right) {
            const mid = (left + right) >>> 1;
            if (cues[mid][field] <= value) left = mid + 1;
            else right = mid;
        }
        return left;
    }

    atTime(seconds) {
        let i = this.upperBound(this.byTime, 'start', seconds) - 1;
        while (i >= 0) {
            const cue = this.byTime[i];
            if (seconds < cue.end) return cue;
            if (!this.maxEnd || this.maxEnd[i] <= seconds) break;
            --i;
        }
        return null;
    }

    atCaret(offset) {
        const cue = this.cues[this.upperBound(this.cues, 'from', offset) - 1];
        // При клике по второй половине последней буквы каретка попадает сразу за слово.
        return cue && offset <= cue.to ? (cue.fallback || cue) : null;
    }

    span(first, last) {
        let start = this.cues[first].start;
        let end = this.cues[last].end;
        if (this.complexSpan) {
            for (let i = first; i <= last; ++i) {
                const cue = this.cues[i].fallback || this.cues[i];
                start = Math.min(start, cue.start);
                end = Math.max(end, cue.end);
            }
        }
        return { start, end };
    }

    interval(from, to, duration) {
        if (from >= to) return null;
        let first = this.upperBound(this.cues, 'to', from);
        let last = this.upperBound(this.cues, 'from', to - 1) - 1;
        // Запятая от соседнего слова, отдельное тире и пробелы не расширяют интервал.
        const touchesWord = c => /[\p{L}\p{N}]/u.test(this.text.slice(Math.max(from, c.from), Math.min(to, c.to)));
        while (first <= last && !touchesWord(this.cues[first])) ++first;
        while (last > first && !touchesWord(this.cues[last])) --last;
        if (first > last) return null;
        const span = this.span(first, last);
        const start = Math.max(0, Math.round(span.start * 1000));
        const end = Math.round(Math.min(span.end, duration) * 1000);
        return end > start ? { start, end } : null;
    }

    edit(value) {
        // Одно изменение textarea. У нетронутых слов сдвигаются лишь координаты,
        // замена нескольких слов остаётся связана со всем исходным интервалом.
        const old = this.text;
        let start = 0;
        let end = old.length;
        const delta = value.length - end;
        while (start < end && old[start] === value[start]) ++start;
        while (end > start && end + delta > start && old[end - 1] === value[end + delta - 1]) --end;
        const first = this.upperBound(this.cues, 'to', start);
        let after = first;
        while (after < this.cues.length && this.cues[after].from < end) ++after;
        if (delta) {
            for (let i = after; i < this.cues.length; ++i) {
                this.cues[i].from += delta;
                this.cues[i].to += delta;
            }
        }
        if (after > first) {
            const left = this.cues[first];
            const right = this.cues[after - 1];
            left.from = Math.min(start, left.from);
            left.to = Math.max(end, right.to) + delta;
            if (left !== right) {
                const span = this.span(first, after - 1);
                left.start = span.start;
                left.end = span.end;
                delete left.fallback;
            }
            const keep = left.to > left.from ? 1 : 0;
            this.cues.splice(first + keep, after - first - keep);
            this.indexTime();
        }
        this.text = value;
        this.dirty = true;
    }
};
