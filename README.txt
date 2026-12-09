CINEFLIX ADMIN VERSION — STARTER BACKEND

WHAT'S INCLUDED
- Public movie catalogue and video player
- Private /admin.html dashboard
- Fixed admin username: Shanto
- First-visit password setup page (password is hashed with bcrypt)
- Admin-only movie upload and delete
- Movie poster upload
- Login rate limiting and session cookie
- Local JSON catalogue and local upload folders

IMPORTANT: This is a Node.js server app, not a static HTML site.
Acode Preview alone cannot run this backend. It must be deployed to a Node.js host.

DEPLOY (GENERAL)
1. Upload this whole folder to a Node.js hosting provider that supports persistent disk storage.
2. Set the start command to: npm start
3. Use Node.js 18 or newer.
4. Set environment variable SESSION_SECRET to a long random secret.
5. Ensure the app's data/ and uploads/ folders are on persistent storage.
6. Open the deployed site. Go to /admin.html.
7. On first visit, create your password for username Shanto. Use 12+ characters.
8. Sign in and upload your own/licensed MP4 or WebM videos and optional poster.
9. Public visitors can view uploaded titles and play the uploaded video.

SECURITY / HOSTING NOTES
- Do not publish the server with the default SESSION_SECRET. Set a unique secret first.
- HTTPS is required in production for secure session cookies.
- The first admin setup endpoint closes automatically once the admin account is created.
- Back up data/admin.json, data/site.json, and uploads/.
- Some free hosts delete local files when restarting or redeploying. Use persistent storage.
- Large uploads need a host with adequate request-size limits, disk space, and bandwidth.
- This starter stores uploaded video files and plays them directly. It does NOT yet transcode to HLS or include a CDN. For adaptive HLS streaming, add an FFmpeg transcoding pipeline and a video CDN/object-storage service. No system can guarantee zero buffering on every connection.
- Use only movies/videos you own or have permission to distribute. Do not upload copyrighted films without authorization.

LOCAL DEVELOPMENT (COMPUTER OR NODE.JS ENVIRONMENT)
npm install
Set SESSION_SECRET in your environment, then:
npm start
Open http://localhost:3000
