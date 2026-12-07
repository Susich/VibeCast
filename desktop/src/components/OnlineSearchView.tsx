import { useRef, useState } from "react";

import { call } from "../lib/api";
import { errorText, formatTime } from "../lib/format";
import type { OnlineSearchResult, OnlineSource, OnlineTrack } from "../lib/types";
import { useStore } from "../store";
import { MusicIcon, PauseIcon, PlayIcon, RefreshIcon, SearchIcon, SpinnerIcon, XIcon } from "./Icons";
import "./OnlineSearchView.css";

const SOURCES: Array<{ id: OnlineSource; label: string }> = [
  { id: "all", label: "Все" },
  { id: "openverse", label: "Openverse" },
  { id: "ccmixter", label: "ccMixter" },
  { id: "archive", label: "Archive.org" },
  { id: "radio", label: "Радио" },
  { id: "radio_ru", label: "Радио РФ" },
];

const QUICK_TAGS = [
  "lofi",
  "ambient",
  "synthwave",
  "jazz",
  "rock",
  "piano",
  "русский рок",
  "поп",
];

export function OnlineSearchView() {
  const player = useStore((state) => state.player);
  const playOnline = useStore((state) => state.playOnline);
  const toggle = useStore((state) => state.toggle);

  const [query, setQuery] = useState("");
  const [source, setSource] = useState<OnlineSource>("all");
  const [results, setResults] = useState<OnlineTrack[]>([]);
  const [loading, setLoading] = useState(false);
  const [hasSearched, setHasSearched] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const reqCounter = useRef(0);

  const runSearch = async (targetQuery: string, targetSource: OnlineSource) => {
    const clean = targetQuery.trim();
    if (!clean) return;
    const reqId = ++reqCounter.current;
    setLoading(true);
    setHasSearched(true);
    setError(null);
    try {
      const res = await call<OnlineSearchResult>("search_online", {
        query: clean,
        source: targetSource,
      });
      if (reqId !== reqCounter.current) return;
      setResults(res.tracks ?? []);
      setError(res.error ?? null);
    } catch (err) {
      if (reqId !== reqCounter.current) return;
      setResults([]);
      setError(errorText(err));
    } finally {
      if (reqId === reqCounter.current) {
        setLoading(false);
      }
    }
  };

  const handleSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    void runSearch(query, source);
  };

  const handleSourceClick = (nextSource: OnlineSource) => {
    if (nextSource === source) return;
    setSource(nextSource);
    if (query.trim()) {
      void runSearch(query, nextSource);
    }
  };

  const handleTagClick = (tag: string) => {
    setQuery(tag);
    void runSearch(tag, source);
  };

  const handleTrackAction = (track: OnlineTrack) => {
    if (player.currentTrackId === track.id) {
      void toggle();
    } else {
      playOnline(track, results);
    }
  };

  return (
    <div className="online-view">
      <div className="online-header">
        <div>
          <h1 className="online-title">Онлайн-поиск</h1>
          <p className="online-subtitle">Бесплатная музыка и радио · только прослушивание, без скачивания</p>
        </div>
      </div>

      <form className="online-search-form" onSubmit={handleSubmit}>
        <div className="online-search-input-wrap">
          <SearchIcon size={17} />
          <input
            type="text"
            className="online-search-input"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder="Название трека, жанр или радиостанция…"
          />
          {query && (
            <button
              type="button"
              className="online-clear-btn"
              onClick={() => setQuery("")}
              title="Очистить"
            >
              <XIcon size={14} />
            </button>
          )}
        </div>
        <button
          type="submit"
          className="primary-button online-search-btn"
          disabled={!query.trim() || loading}
        >
          {loading ? <SpinnerIcon size={15} className="spin" /> : <SearchIcon size={15} />}
          <span>Найти</span>
        </button>
      </form>

      <div className="online-sources">
        {SOURCES.map((s) => (
          <button
            key={s.id}
            type="button"
            className={`online-source-chip ${source === s.id ? "active" : ""}`}
            onClick={() => handleSourceClick(s.id)}
          >
            {s.label}
          </button>
        ))}
      </div>

      <div className="online-body">
        {loading ? (
          <div className="online-center-state">
            <SpinnerIcon size={28} className="spin" />
            <p>Ищем бесплатные треки и радиостанции…</p>
          </div>
        ) : error ? (
          <div className="online-center-state">
            <div className="online-error-box">
              <p>{error}</p>
              <button
                type="button"
                className="primary-button compact"
                onClick={() => void runSearch(query, source)}
              >
                <RefreshIcon size={14} />
                <span>Повторить</span>
              </button>
            </div>
          </div>
        ) : !hasSearched ? (
          <div className="online-suggestions-card">
            <h3>Быстрый поиск по жанрам и радио</h3>
            <p>
              Поиск работает по открытым библиотекам Openverse (Jamendo), ccMixter, Internet Archive и каталогу
              онлайн-радио Radio Browser (включая российские станции). Треки воспроизводятся напрямую через mpv без
              сохранения на диск.
            </p>
            <div className="online-tag-grid">
              {QUICK_TAGS.map((tag) => (
                <button
                  key={tag}
                  type="button"
                  className="online-tag-chip"
                  onClick={() => handleTagClick(tag)}
                >
                  #{tag}
                </button>
              ))}
            </div>
          </div>
        ) : results.length === 0 ? (
          <div className="online-center-state">
            <MusicIcon size={32} />
            <h3>Ничего не найдено</h3>
            <p>Попробуйте другой запрос или выберите источник «Все».</p>
          </div>
        ) : (
          <>
            <div className="online-results-meta">Найдено результатов: {results.length}</div>
            <div className="online-list">
              {results.map((track) => {
                const isCurrent = player.currentTrackId === track.id;
                const isPlaying = isCurrent && !player.paused;
                const isLoadingTrack = isCurrent && player.loading;

                return (
                  <div
                    key={track.id}
                    className={`online-row ${isCurrent ? "is-active" : ""}`}
                    onDoubleClick={() => handleTrackAction(track)}
                  >
                    <button
                      type="button"
                      className="online-play-btn"
                      onClick={() => handleTrackAction(track)}
                      title={isPlaying ? "Пауза" : "Воспроизвести"}
                    >
                      {isLoadingTrack ? (
                        <SpinnerIcon size={15} className="spin" />
                      ) : isPlaying ? (
                        <PauseIcon size={15} />
                      ) : (
                        <PlayIcon size={15} />
                      )}
                    </button>

                    <div className="online-row-main">
                      <div className="online-row-title">{track.title}</div>
                      <div className="online-row-artist">{track.artist}</div>
                    </div>

                    <div className="online-row-badges">
                      <span className="online-badge">{track.sourceLabel}</span>
                      {track.isLive ? (
                        <span className="online-badge is-live">LIVE</span>
                      ) : track.durationMs > 0 ? (
                        <span className="online-badge">{formatTime(track.durationMs / 1000)}</span>
                      ) : null}
                      {track.format && (
                        <span className="online-badge is-format">{track.format}</span>
                      )}
                      {track.license && (
                        <span className="online-badge">{track.license}</span>
                      )}
                    </div>
                  </div>
                );
              })}
            </div>
          </>
        )}
      </div>
    </div>
  );
}
