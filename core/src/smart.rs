//! Smart playlists: rules ("4 stars and up, not played in 3 months") that Plex itself keeps filled,
//! so they show and stay up to date in every Plex app.

use crate::plex::s;
use crate::Core;
use anyhow::{bail, Result};
use reqwest::Method;
use serde::Deserialize;

/// The rules, as the page has them. 0 or empty: any.
#[derive(Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct SmartRules {
    /// At least this many stars (1 to 5).
    pub stars: u32,
    /// A genre of the album: its key (see plex_browse_values).
    pub genre: String,
    pub year_from: u32,
    pub year_to: u32,
    /// "never", "idle" (not in the last `played_days`, or never), "lately" (in them) or "often"
    /// (at least `plays` times).
    pub played: String,
    pub played_days: u32,
    pub plays: u32,
    /// Added in the last this many days.
    pub added_days: u32,
    /// "random", "rating", "plays", "oldest" (longest since played) or "added".
    pub order: String,
    pub limit: u32,
}

/// The rules as Plex's filters ("userRating>>=7" is "more than 7", of 10).
fn filters(r: &SmartRules) -> Result<Vec<(&'static str, String)>> {
    let mut q = Vec::new();
    if r.stars > 0 {
        q.push(("userRating>>", (r.stars.min(5) * 2 - 1).to_string()));
    }
    if !r.genre.is_empty() {
        if !r.genre.bytes().all(|b| b.is_ascii_digit()) {
            bail!("That isn't one of Plex's genres.");
        }
        q.push(("album.genre", r.genre.clone()));
    }
    if r.year_from > 0 && r.year_to > 0 && r.year_from > r.year_to {
        bail!("The first year is after the last one.");
    }
    if r.year_from > 0 {
        q.push(("album.year>>", (r.year_from - 1).to_string()));
    }
    if r.year_to > 0 {
        q.push(("album.year<<", (r.year_to + 1).to_string()));
    }
    let ago = |days: u32| format!("-{}d", days.max(1));
    match r.played.as_str() {
        "" => {}
        "never" => q.push(("viewCount", "0".into())),
        // (a song never played has no last time: asked for beside it)
        "idle" => q.extend([("push", "1".into()), ("lastViewedAt<<", ago(r.played_days)), ("or", "1".into()), ("viewCount", "0".into()), ("pop", "1".into())]),
        "lately" => q.push(("lastViewedAt>>", ago(r.played_days))),
        "often" => q.push(("viewCount>>", (r.plays.max(1) - 1).to_string())),
        x => bail!("Unknown rule: {x}"),
    }
    if r.added_days > 0 {
        q.push(("addedAt>>", ago(r.added_days)));
    }
    Ok(q)
}

fn order(r: &SmartRules) -> &'static str {
    match r.order.as_str() {
        "rating" => "userRating:desc",
        "plays" => "viewCount:desc",
        "oldest" => "lastViewedAt:asc",
        "added" => "addedAt:desc",
        _ => "random",
    }
}

fn encode(v: &str) -> String {
    v.bytes().map(|b| if b.is_ascii_alphanumeric() || b"-_.~".contains(&b) { (b as char).to_string() } else { format!("%{b:02X}") }).collect()
}

/// The address of the songs, as a playlist keeps it.
fn address(section: &str, r: &SmartRules) -> Result<String> {
    let mut q: Vec<(&str, String)> = vec![("type", "10".into()), ("sort", order(r).into())];
    q.extend(filters(r)?);
    if r.limit > 0 {
        q.push(("limit", r.limit.to_string()));
    }
    let q: Vec<String> = q.iter().map(|(k, v)| format!("{k}={}", encode(v))).collect();
    Ok(format!("/library/sections/{section}/all?{}", q.join("&")))
}

impl Core {
    /// How many songs fit the rules now (before the limit).
    pub fn plex_smart_count(&self, r: &SmartRules) -> Result<u64> {
        let sec = self.section_key()?;
        let mut q: Vec<(&str, String)> = vec![("type", "10".into())];
        q.extend(filters(r)?);
        q.extend([("X-Plex-Container-Start", "0".into()), ("X-Plex-Container-Size", "0".into())]);
        let v = self.plex_get(&format!("/library/sections/{sec}/all"), &q)?;
        let mc = &v["MediaContainer"];
        Ok(mc["totalSize"].as_u64().or_else(|| mc["size"].as_u64()).unwrap_or(0))
    }

    /// Makes the smart playlist. Returns its key.
    pub fn plex_smart_new(&self, title: &str, r: &SmartRules) -> Result<String> {
        let title = title.trim();
        if title.is_empty() {
            bail!("Give the playlist a name.");
        }
        let at = address(&self.section_key()?, r)?;
        let uri = format!("server://{}/com.plexapp.plugins.library{at}", self.plex_machine_id()?);
        let v = self.plex_call(Method::POST, "/playlists", &[("type", "audio".into()), ("title", title.to_string()), ("smart", "1".into()), ("uri", uri)])?;
        let key = s(&v["MediaContainer"]["Metadata"][0]["ratingKey"]);
        if key.is_empty() {
            bail!("Plex didn't make the playlist.");
        }
        Ok(key)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testkit::{plex, Asked};

    #[test]
    fn rules_become_plex_filters() {
        let r = SmartRules { stars: 4, genre: "12".into(), year_from: 1990, year_to: 1999, played: "idle".into(), played_days: 90, added_days: 30, order: "oldest".into(), limit: 50, ..Default::default() };
        assert_eq!(
            address("3", &r).unwrap(),
            "/library/sections/3/all?type=10&sort=lastViewedAt%3Aasc&userRating>>=7&album.genre=12&album.year>>=1989&album.year<<=2000&push=1&lastViewedAt<<=-90d&or=1&viewCount=0&pop=1&addedAt>>=-30d&limit=50"
        );
        assert_eq!(address("3", &SmartRules::default()).unwrap(), "/library/sections/3/all?type=10&sort=random");
        assert!(filters(&SmartRules { genre: "1&x=2".into(), ..Default::default() }).is_err());
        assert!(filters(&SmartRules { year_from: 2001, year_to: 1999, ..Default::default() }).is_err());
    }

    #[test]
    fn counts_and_makes_a_smart_playlist() {
        let (bx, asked) = plex("smart", |a: &Asked| match (a.method.as_str(), a.path.as_str()) {
            ("GET", "/library/sections/1/all") => Some(r#"{"MediaContainer":{"size":0,"totalSize":142}}"#.into()),
            ("GET", "/identity") => Some(r#"{"MediaContainer":{"machineIdentifier":"abc"}}"#.into()),
            ("POST", "/playlists") => Some(r#"{"MediaContainer":{"Metadata":[{"ratingKey":"77"}]}}"#.into()),
            _ => None,
        });
        let r = SmartRules { stars: 5, played: "often".into(), plays: 10, limit: 25, ..Default::default() };
        assert_eq!(bx.core().plex_smart_count(&r).unwrap(), 142);
        assert!(bx.core().plex_smart_new("  ", &r).is_err());
        assert_eq!(bx.core().plex_smart_new("Best", &r).unwrap(), "77");
        let last = asked.lock().unwrap().last().unwrap().clone();
        assert_eq!(last.get("smart").as_deref(), Some("1"));
        assert_eq!(last.get("uri").as_deref(), Some("server://abc/com.plexapp.plugins.library/library/sections/1/all?type=10&sort=random&userRating>>=9&viewCount>>=9&limit=25"));
    }
}
