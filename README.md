# huzro.com, as deployed

This branch holds the whole huzro.com site as it is uploaded to Cloudflare Pages (project `huzro`), built from
`web/home` on `main` plus the live pages that aren't built there. A push here deploys it (see
`.github/workflows/deploy-site.yml`).

`legacy/` is Huzro Legacy as its own site, legacy.huzro.com (Cloudflare Pages project `legacy`), with the
language versions under `/id/`, `/ko/`, `/hi/` and `/zh/`. A push that changes it deploys it (see
`.github/workflows/deploy-legacy.yml`).

The old Legacy addresses on huzro.com (and on id, ko, hi and zh.huzro.com) answer with a 301 to legacy.huzro.com;
the rules are in `site/_redirects`.
