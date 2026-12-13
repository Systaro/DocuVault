# Link previews in Slack

When someone posts a link to a document in Slack, Slack shows a preview under the
message: the document's title, a short description and its preview image. This
works for documents that are not shared publicly too, through a small Slack app
that each installation creates for itself.

This is optional. Without the app, Slack shows a preview only for public share
links, the way it does for any web page.

## What a preview shows, and to whom

Everyone in a channel sees a preview, so what it may contain is decided by the
person who posted the link:

- **Documents and spaces** show their title, description and preview image only
  when the poster can open them here. The poster is the person who connected
  that Slack account under **Account → Slack**, or else the one whose login here
  is the email address of their Slack account. Someone matched by neither gets a
  private message from Slack inviting them to connect, and no preview; someone
  without access to the space gets no preview.
- **Channels shared with another organisation** (Slack Connect) never show a
  preview of a document or space.
- **While a link is still in the message box**, Slack asks before it knows the
  channel, so that preview is built from the URL alone (the file name and the
  space path). The full preview follows once the message is posted.
- **Share links** show what anyone with the link would see. One with a password
  shows its name only.

Title and description come from the document itself: the first heading, then the
page's own `<meta name="description">` or its first paragraph. The image is the
one the document names in `<meta property="og:image" content="…">`, otherwise its
first PNG, JPEG or GIF image. Slack shows no SVG.

A document without such an image, and every link to a space, shows a small icon
beside the text instead: the space's logo, else the logo of the space it sits
in, else the installation's favicon (Admin → Branding), else the product icon.
Here too only PNG, JPEG and GIF count, so an SVG or WebP logo is skipped.

## Giving a document a preview image

Put a JPEG next to the document and name it in the page's head:

```html
<meta property="og:image" content="report.preview.jpg">
```

A screenshot of the rendered page works well: 1200×630 for a screen layout, the
first page for an A4 layout, saved as a JPEG under 150 KB. AI agents connected
over MCP are told to do this whenever they create or replace an HTML document,
and when one saves or uploads an HTML page without the tag, the answer to that
write reminds it.
A base64 `data:` URI works as well, but it travels with every read of the
document, so a separate file is the better choice.

## Setting it up

You need to be a super admin here, and allowed to create apps in your Slack
workspace (or have someone who is).

1. Open **Admin → Settings → Slack link previews** and click **Copy manifest**.
   The manifest is made for this installation: its name, its domain and the
   address Slack sends events to (`https://<your host>/api/integrations/slack/events`).
2. On [api.slack.com/apps](https://api.slack.com/apps?new_app=1) choose
   **Create New App**, then **From a manifest**, pick the workspace, paste the
   manifest and create the app. Slack checks the event address right away, and
   this installation answers that check before the secret is saved.
3. **Install to Workspace** (under *Install App*) and allow the requested
   permissions.
4. Copy the **Bot User OAuth Token** (`xoxb-…`, under *OAuth & Permissions*) and,
   under *Basic Information*, the **Signing Secret**, **Client ID** and **Client
   Secret** into the settings card and click **Save Slack settings**. **Test
   connection** shows the workspace the token belongs to. Paste them into the
   card directly rather than sending them anywhere else.
5. Post a link to a document in a channel. The preview appears a second or two
   after the message.

## Connecting a Slack account

When someone's Slack email is not their login here (an alias, a second domain),
they connect their Slack account once: **Account → Slack → Connect Slack** signs
them in with Slack and stores the link. Slack offers the same page when they
post a link it could not match. **Disconnect Slack** removes the link again.
This needs the client ID and secret from step 4; without them the section is
hidden and only the email match applies.

An app created from an older manifest lacks the address Sign in with Slack returns
to. Copy the manifest again and paste it under *App Manifest* in the app's
settings, or add `https://<your host>/api/integrations/slack/connect/callback`
under *OAuth & Permissions → Redirect URLs*.

The app asks for these permissions: `links:read` and `links:write` to see and
preview links to your domain, `users:read` and `users:read.email` to find the
poster's account by email, and `files:write` to upload preview images. Images
are uploaded without being shared to any channel.

The token and both secrets are stored encrypted. They can also be set with the
environment variables `SLACK_BOT_TOKEN`, `SLACK_SIGNING_SECRET`, `SLACK_CLIENT_ID`
and `SLACK_CLIENT_SECRET`; a value saved in the settings card takes precedence.

## Things to know

- Slack caches previews. A message posted before the app was installed keeps its
  old preview; post the link again.
- Once the app handles your domain, Slack no longer fetches previews of it by
  itself, so share links are previewed by the app too.
- Slack sends events only to an address it can reach from the internet over
  HTTPS.
- To turn previews off, uninstall the app in Slack.
