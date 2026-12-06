import { useId, useState, type KeyboardEvent } from 'react';
import { genreFromText, MAX_GENRE_INPUT_LENGTH, MAX_GENRE_LENGTH, MAX_GENRES } from './movieSchema';

/**
 * Genres as tags: type one and press Enter or a comma (or leave the field) to add it; × or Backspace on an empty
 * field removes. Duplicates are ignored regardless of case (catalog normalises genres: "sci-fi" becomes "Sci-Fi").
 * Suggestions come from the genres already in use.
 */
export function GenreTagsInput({
  value,
  onChange,
  onBlur,
  suggestions = [],
  error,
}: {
  value: string[];
  onChange: (genres: string[]) => void;
  onBlur?: () => void;
  suggestions?: readonly string[];
  error?: string;
}) {
  const id = useId();
  const [text, setText] = useState('');
  const [note, setNote] = useState<string | null>(null);

  const add = () => {
    const genre = genreFromText(text);
    setText('');
    if (!genre) return;
    if (genre.length > MAX_GENRE_LENGTH) {
      setNote(`A genre has at most ${MAX_GENRE_LENGTH} characters.`);
      return;
    }
    if (value.some((g) => g.toLowerCase() === genre.toLowerCase())) {
      setNote(`${genre} is already in the list.`);
      return;
    }
    if (value.length >= MAX_GENRES) {
      setNote(`Use at most ${MAX_GENRES} genres.`);
      return;
    }
    setNote(null);
    onChange([...value, genre]);
  };

  const onKeyDown = (event: KeyboardEvent<HTMLInputElement>) => {
    if (event.key === 'Enter' || event.key === ',') {
      event.preventDefault();
      add();
    } else if (event.key === 'Backspace' && text === '' && value.length > 0) {
      onChange(value.slice(0, -1));
    }
  };

  const message = note ?? error;
  return (
    <div>
      <label htmlFor={id} className="block text-sm font-medium text-slate-700">
        Genres
      </label>
      <div
        className={`mt-1 flex flex-wrap items-center gap-1.5 rounded-md border bg-white px-2 py-1.5 ${
          error ? 'border-red-500' : 'border-slate-300'
        }`}
      >
        <ul aria-label="Selected genres" className="contents">
          {value.map((genre) => (
            <li
              key={genre}
              className="flex items-center gap-1 rounded-full bg-slate-100 py-0.5 pr-1 pl-2.5 text-sm"
            >
              {genre}
              <button
                type="button"
                aria-label={`Remove ${genre}`}
                onClick={() => onChange(value.filter((g) => g !== genre))}
                className="rounded-full px-1 text-slate-500 hover:bg-slate-200 hover:text-slate-900"
              >
                ×
              </button>
            </li>
          ))}
        </ul>
        <input
          id={id}
          value={text}
          maxLength={MAX_GENRE_INPUT_LENGTH}
          list={`${id}-suggestions`}
          onChange={(e) => {
            setNote(null);
            setText(e.target.value);
          }}
          onKeyDown={onKeyDown}
          onBlur={() => {
            add();
            onBlur?.();
          }}
          aria-invalid={error ? true : undefined}
          aria-describedby={`${id}-hint${message ? ` ${id}-error` : ''}`}
          className="min-w-32 flex-1 border-0 px-1 py-1 text-sm focus:ring-0 focus:outline-none"
        />
        <datalist id={`${id}-suggestions`}>
          {suggestions
            .filter((s) => !value.some((g) => g.toLowerCase() === s.toLowerCase()))
            .map((s) => (
              <option key={s} value={s} />
            ))}
        </datalist>
      </div>
      <p id={`${id}-hint`} className="mt-1 text-xs text-slate-500">
        Press Enter or a comma to add a genre; up to {MAX_GENRES}.
      </p>
      {message && (
        <p id={`${id}-error`} className="mt-1 text-sm text-red-700">
          {message}
        </p>
      )}
    </div>
  );
}
