//! Smart playlists: rules ("4 stars and up, not played in 3 months") that Plex itself keeps filled,
//! so they show and stay up to date in every Plex app.

use crate::plex::s;
use crate::Core;
use anyhow::{bail, Context, Result};
use reqwest::Method;
use serde::{Deserialize, Serialize};

/// The rules, as the page has them. 0 or empty: any.
#[derive(Serialize, Deserialize, Clone, Debug, Default, PartialEq)]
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
    /// "random", "rating", "plays", "oldest" (longest since played), "added", or "own": another
    /// order, set in another Plex app (`own_order`, as Plex has it).
    pub order: String,
    pub own_order: String,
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

fn order(r: &SmartRules) -> &str {
    match r.order.as_str() {
        "own" => &r.own_order,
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
    let mut q: Vec<(&str, String)> = vec![("type", "10".into())];
    if !order(r).is_empty() {
        q.push(("sort", order(r).into()));
    }
    q.extend(filters(r)?);
    if r.limit > 0 {
        q.push(("limit", r.limit.to_string()));
    }
    let q: Vec<String> = q.iter().map(|(k, v)| format!("{k}={}", encode(v))).collect();
    Ok(format!("/library/sections/{section}/all?{}", q.join("&")))
}

pub(crate) fn decode(v: &str) -> String {
    let b = v.as_bytes();
    let mut out = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        let hex = |at: usize| b.get(at).and_then(|c| (*c as char).to_digit(16));
        match (b[i], hex(i + 1), hex(i + 2)) {
            (b'%', Some(h), Some(l)) => {
                out.push((h * 16 + l) as u8);
                i += 3;
            }
            (c, ..) => {
                out.push(c);
                i += 1;
            }
        }
    }
    String::from_utf8_lossy(&out).into_owned()
}

/// A playlist's own rules, from the address Plex keeps ("content": the address of its songs, encoded
/// once more behind "library://x/directory/"), and the library they're for. None when there's
/// anything in them that SmartRules can't say, so that saving never drops a rule set in another
/// Plex app. (SmartRules.kt has the same.)
fn read(content: &str) -> Option<(String, SmartRules)> {
    const AT: &str = "/library/sections/";
    let whole = if content.contains(AT) { content.to_string() } else { decode(content) };
    let (section, q) = whole[whole.find(AT)? + AT.len()..].split_once("/all?")?;
    if section.is_empty() || !section.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let mut r = SmartRules { order: "own".into(), ..Default::default() };
    let mut of_songs = false;
    let mut left: Vec<(String, String)> = Vec::new();
    for part in q.split('&').filter(|p| !p.is_empty()) {
        let (k, v) = part.split_once('=')?;
        let (k, v) = (decode(k), decode(v));
        match k.strip_prefix("track.").unwrap_or(&k) {
            "type" => of_songs = v == "10",
            "limit" => r.limit = v.parse().ok()?,
            "sort" => {
                let known = ["random", "rating", "plays", "oldest", "added"].into_iter().find(|o| order(&SmartRules { order: o.to_string(), ..Default::default() }) == v);
                match known {
                    Some(o) => r.order = o.into(),
                    None => r.own_order = v,
                }
            }
            // (rules side by side all count anyway)
            "and" => {}
            k => left.push((k.into(), v)),
        }
    }
    if !of_songs {
        return None;
    }
    let days = |v: &str| v.strip_prefix('-')?.strip_suffix('d')?.parse::<u32>().ok().filter(|d| *d > 0);
    // "Not lately, or never" is a group of its own.
    if let Some(i) = left.windows(5).position(|w| w.iter().map(|x| x.0.as_str()).eq(["push", "lastViewedAt<<", "or", "viewCount", "pop"]) && w[3].1 == "0") {
        r.played = "idle".into();
        r.played_days = days(&left[i + 1].1)?;
        left.drain(i..i + 5);
    }
    // One around everything changes nothing. (Any other is refused below.)
    if left.len() > 1 && left[0].0 == "push" && left[left.len() - 1].0 == "pop" {
        left.pop();
        left.remove(0);
    }
    let year = |y: Option<u32>| y.filter(|y| (1900..=2100).contains(y));
    for (k, v) in left {
        let n = v.parse::<u32>().ok();
        // (each once: Plex would want both of two)
        match k.as_str() {
            "userRating>>" if r.stars == 0 => r.stars = n.filter(|n| n % 2 == 1 && *n < 10)?.div_ceil(2),
            "album.genre" if r.genre.is_empty() && n.is_some() => r.genre = v,
            "album.year>>" if r.year_from == 0 => r.year_from = year(n?.checked_add(1))?,
            "album.year<<" if r.year_to == 0 => r.year_to = year(n?.checked_sub(1))?,
            "viewCount" if r.played.is_empty() && n == Some(0) => r.played = "never".into(),
            "viewCount>>" if r.played.is_empty() => {
                r.played = "often".into();
                r.plays = n?.checked_add(1)?;
            }
            "lastViewedAt>>" if r.played.is_empty() => {
                r.played = "lately".into();
                r.played_days = days(&v)?;
            }
            "addedAt>>" if r.added_days == 0 => r.added_days = days(&v)?,
            _ => return None,
        }
    }
    Some((section.to_string(), r))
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
        let uri = self.smart_uri(r)?;
        let v = self.plex_call(Method::POST, "/playlists", &[("type", "audio".into()), ("title", title.to_string()), ("smart", "1".into()), ("uri", uri)])?;
        let key = s(&v["MediaContainer"]["Metadata"][0]["ratingKey"]);
        if key.is_empty() {
            bail!("Plex didn't make the playlist.");
        }
        Ok(key)
    }

    fn smart_uri(&self, r: &SmartRules) -> Result<String> {
        let at = address(&self.section_key()?, r)?;
        Ok(format!("server://{}/com.plexapp.plugins.library{at}", self.plex_machine_id()?))
    }

    /// The rules a smart playlist has now.
    pub fn plex_smart_rules(&self, key: &str) -> Result<SmartRules> {
        let v = self.plex_get(&format!("/playlists/{key}"), &[])?;
        let (section, r) = read(&s(&v["MediaContainer"]["Metadata"][0]["content"])).context("This playlist has rules that Plexora can't show. Change them in Plex.")?;
        if section != self.section_key()? {
            bail!("This playlist is filled from another library in Plex. Switch to that library to change its rules.");
        }
        Ok(r)
    }

    /// Gives a smart playlist other rules. Its name, cover and description stay.
    pub fn plex_smart_change(&self, key: &str, r: &SmartRules) -> Result<()> {
        self.plex_call(Method::PUT, &format!("/playlists/{key}/items"), &[("uri", self.smart_uri(r)?)])?;
        Ok(())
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

    /// As Plex 1.43 gives an address back.
    fn kept(at: &str) -> String {
        format!("library://x/directory/{}", encode(at).replace('.', "%2E"))
    }

    #[test]
    fn rules_are_read_back() {
        let some = SmartRules { stars: 4, genre: "12".into(), year_from: 1990, year_to: 1999, played: "idle".into(), played_days: 90, added_days: 30, order: "oldest".into(), limit: 50, ..Default::default() };
        let all = [
            some.clone(),
            SmartRules { order: "random".into(), ..Default::default() },
            SmartRules { stars: 1, played: "never".into(), order: "rating".into(), ..Default::default() },
            SmartRules { played: "lately".into(), played_days: 7, order: "plays".into(), ..Default::default() },
            SmartRules { played: "often".into(), plays: 10, order: "added".into(), limit: 25, ..Default::default() },
            SmartRules { order: "own".into(), own_order: "artist.titleSort:desc,album.year".into(), ..Default::default() },
            SmartRules { order: "own".into(), ..Default::default() },
        ];
        for r in all {
            assert_eq!(read(&kept(&address("3", &r).unwrap())), Some(("3".into(), r)));
        }
        // As other apps write them: with "track.", "and" and a group around it all.
        let theirs = "/library/sections/3/all?type=10&sort=titleSort&push=1&track.userRating>>=7&and=1&push=1&track.lastViewedAt<<=-90d&or=1&track.viewCount=0&pop=1&pop=1";
        let r = SmartRules { stars: 4, played: "idle".into(), played_days: 90, order: "own".into(), own_order: "titleSort".into(), ..Default::default() };
        assert_eq!(read(&kept(theirs)), Some(("3".into(), r.clone())));
        assert_eq!(read(&format!("server://abc/com.plexapp.plugins.library{theirs}")), Some(("3".into(), r)));
    }

    #[test]
    fn rules_it_cant_show_are_refused() {
        for q in [
            "type=9",
            "type=10&artist.id=5",
            "type=10&userRating>>=6",
            "type=10&userRating=8",
            "type=10&album.genre=4,5",
            "type=10&album.genre=4&album.genre=5",
            "type=10&addedAt>>=-3mon",
            "type=10&lastViewedAt<<=-90d",
            "type=10&viewCount=0&viewCount>>=4",
            "type=10&push=1&userRating>>=7&or=1&addedAt>>=-30d&pop=1",
            "type=10&push=1&lastViewedAt<<=-90d&or=1&viewCount=0&pop=1&or=1&userRating>>=7",
            "type=10&push=1&userRating>>=7&pop=1&push=1&addedAt>>=-30d&pop=1",
        ] {
            assert_eq!(read(&kept(&format!("/library/sections/3/all?{q}"))), None, "{q}");
        }
        assert_eq!(read(""), None);
    }

    #[test]
    fn a_smart_playlist_gets_other_rules() {
        let (bx, asked) = plex("smart-change", |a: &Asked| match (a.method.as_str(), a.path.as_str()) {
            ("GET", "/playlists/77") => Some(format!(r#"{{"MediaContainer":{{"Metadata":[{{"content":"{}"}}]}}}}"#, kept("/library/sections/1/all?type=10&sort=random&userRating>>=9&limit=25"))),
            ("GET", "/playlists/78") => Some(format!(r#"{{"MediaContainer":{{"Metadata":[{{"content":"{}"}}]}}}}"#, kept("/library/sections/2/all?type=10"))),
            ("GET", "/identity") => Some(r#"{"MediaContainer":{"machineIdentifier":"abc"}}"#.into()),
            ("PUT", "/playlists/77/items") => Some("{}".into()),
            _ => None,
        });
        let mut r = bx.core().plex_smart_rules("77").unwrap();
        assert_eq!((r.stars, r.limit), (5, 25));
        assert!(bx.core().plex_smart_rules("78").unwrap_err().to_string().contains("another library"));
        r.stars = 4;
        bx.core().plex_smart_change("77", &r).unwrap();
        let last = asked.lock().unwrap().last().unwrap().clone();
        assert_eq!(last.get("uri").as_deref(), Some("server://abc/com.plexapp.plugins.library/library/sections/1/all?type=10&sort=random&userRating>>=7&limit=25"));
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
