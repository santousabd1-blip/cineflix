const express = require('express');
const session = require('express-session');
const helmet = require('helmet');
const rateLimit = require('express-rate-limit');
const multer = require('multer');
const bcrypt = require('bcryptjs');
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');

const {
  S3Client,
  PutObjectCommand,
  GetObjectCommand,
  DeleteObjectCommand
} = require('@aws-sdk/client-s3');

const app = express();
app.set('trust proxy', 1);

const PORT = process.env.PORT || 3000;
const ROOT = __dirname;
const PUBLIC_DIR = path.join(ROOT, 'public');
const TEMP = '/tmp/cineflix-uploads';

fs.mkdirSync(TEMP, { recursive: true });

const requiredEnv = [
  'AWS_ACCESS_KEY_ID',
  'AWS_SECRET_ACCESS_KEY',
  'AWS_ENDPOINT_URL_S3',
  'S3_BUCKET',
  'SESSION_SECRET'
];

for (const key of requiredEnv) {
  if (!process.env[key]) {
    throw new Error('Missing environment variable: ' + key);
  }
}

const s3 = new S3Client({
  endpoint: process.env.AWS_ENDPOINT_URL_S3,
  region: process.env.AWS_REGION || 'auto',
  credentials: {
    accessKeyId: process.env.AWS_ACCESS_KEY_ID,
    secretAccessKey: process.env.AWS_SECRET_ACCESS_KEY
  }
});

const BUCKET = process.env.S3_BUCKET;

const KEYS = {
  analytics: 'cineflix/analytics.json',
  site: 'cineflix/site.json',
  admin: 'cineflix/admin.json',
  categories: 'cineflix/categories.json',
  visitors: 'cineflix/visitors.json',
  settings: 'cineflix/settings.json'
};

const DEFAULT_CATEGORIES = [
  'Bangla',
  'Hindi',
  'English',
  'Web Series',
  'Cartoon',
  'Other'
];

app.use(helmet({
  contentSecurityPolicy: false,
  crossOriginEmbedderPolicy: false
}));

app.use(express.json({ limit: '2mb' }));
app.use(express.urlencoded({ extended: true }));

app.use(session({
  name: 'cineflix.sid',
  secret: process.env.SESSION_SECRET,
  resave: false,
  saveUninitialized: false,
  cookie: {
    httpOnly: true,
    secure: 'auto',
    sameSite: 'lax',
    maxAge: 7 * 24 * 60 * 60 * 1000
  }
}));

app.use(express.static(PUBLIC_DIR));

function sendPublicHtml(filename) {
  return (req, res) => {
    const filePath = path.join(PUBLIC_DIR, filename);
    if (!fs.existsSync(filePath)) {
      return res.status(404).send(`${filename} missing in public folder.`);
    }
    res.set('Cache-Control', 'no-store');
    res.sendFile(filePath);
  };
}

app.get('/', sendPublicHtml('index.html'));
app.get('/index.html', sendPublicHtml('index.html'));
app.get('/visitor.html', sendPublicHtml('visitor.html'));
app.get('/admin.html', sendPublicHtml('admin.html'));

const loginLimiter = rateLimit({
  windowMs: 15 * 60 * 1000,
  limit: 10,
  standardHeaders: 'draft-7',
  legacyHeaders: false,
  message: {
    error: 'Too many login attempts. Try again later.'
  }
});

function isMissing(error) {
  return !!error && (
    error.name === 'NoSuchKey' ||
    error.name === 'NotFound' ||
    error.$metadata?.httpStatusCode === 404
  );
}

async function getJson(key, fallback) {
  try {
    const result = await s3.send(new GetObjectCommand({
      Bucket: BUCKET,
      Key: key
    }));

    return JSON.parse(
      await result.Body.transformToString()
    );
  } catch (error) {
    if (isMissing(error)) return fallback;
    throw error;
  }
}

async function putJson(key, value) {
  await s3.send(new PutObjectCommand({
    Bucket: BUCKET,
    Key: key,
    Body: JSON.stringify(value),
    ContentType: 'application/json; charset=utf-8'
  }));
}

async function getMovies() {
  const data = await getJson(KEYS.site, { movies: [] });
  return Array.isArray(data.movies) ? data.movies : [];
}

async function saveMovies(movies) {
  await putJson(KEYS.site, { movies });
}

async function getAdmin() {
  return getJson(KEYS.admin, null);
}

async function getVisitors() {
  const data = await getJson(KEYS.visitors, []);
  return Array.isArray(data) ? data : [];
}

async function saveVisitors(visitors) {
  await putJson(KEYS.visitors, visitors);
}

async function getSettings() {
  const settings = await getJson(KEYS.settings, {
    requireVisitorLogin: true,
    customBannerHtml: ''
  });

  return {
    requireVisitorLogin: settings?.requireVisitorLogin !== false,
    customBannerHtml: typeof settings?.customBannerHtml === 'string'
      ? settings.customBannerHtml
      : ''
  };
}

async function saveSettings(settings) {
  await putJson(KEYS.settings, {
    requireVisitorLogin: settings?.requireVisitorLogin !== false,
    customBannerHtml: typeof settings?.customBannerHtml === 'string'
      ? settings.customBannerHtml.slice(0, 15000)
      : ''
  });
}

// =====================================
// ANALYTICS STORAGE
// =====================================

async function getAnalytics() {
  const data = await getJson(KEYS.analytics, {
    totalViews: 0,
    movies: {},
    recentActivity: []
  });

  return {
    totalViews: Number(data.totalViews) || 0,
    movies: data.movies || {},
    recentActivity: Array.isArray(data.recentActivity)
      ? data.recentActivity
      : []
  };
}

async function recordMovieView(movie) {
  const analytics = await getAnalytics();
  const now = new Date().toISOString();

  analytics.totalViews++;

  if (!analytics.movies[movie.id]) {
    analytics.movies[movie.id] = {
      views: 0,
      lastViewed: null
    };
  }

  analytics.movies[movie.id].views++;
  analytics.movies[movie.id].lastViewed = now;

  analytics.recentActivity.unshift({
    movieId: movie.id,
    title: movie.title,
    viewedAt: now
  });

  analytics.recentActivity = analytics.recentActivity.slice(0, 20);

  await putJson(KEYS.analytics, analytics);
}

// =====================================
// CATEGORIES
// =====================================

async function getCategories() {
  const saved = await getJson(KEYS.categories, []);
  const categories = [...DEFAULT_CATEGORIES];

  if (Array.isArray(saved)) {
    for (const item of saved) {
      const name = String(item || '').trim();

      if (
        name &&
        !categories.some(
          existing => existing.toLowerCase() === name.toLowerCase()
        )
      ) {
        categories.push(name);
      }
    }
  }

  return categories;
}

async function saveCategories(categories) {
  await putJson(KEYS.categories, categories);
}

async function cleanCategory(value) {
  const name = String(value || 'Other').trim();
  const categories = await getCategories();

  return categories.find(
    item => item.toLowerCase() === name.toLowerCase()
  ) || 'Other';
}

function categorySlug(value) {
  const name = String(value || 'Other').trim();

  const slug = name
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 30);

  if (!slug) {
    const hash = crypto.createHash('sha256')
      .update(name)
      .digest('hex')
      .slice(0, 10);

    return `category-${hash}`;
  }

  return slug;
}

// =====================================
// AUTHENTICATION
// =====================================

function requireAdmin(req, res, next) {
  if (!req.session || !req.session.isAdmin) {
    return res.status(401).json({
      error: 'Admin login required.'
    });
  }

  next();
}

function cleanFile(file) {
  if (file?.path) {
    fs.promises.unlink(file.path).catch(() => {});
  }
}

function makeFilename(file) {
  return crypto.randomUUID() +
    path.extname(file.originalname).toLowerCase();
}

// =====================================
// MEDIA STORAGE
// =====================================

async function uploadToStorage(file, folder, category = 'Other') {
  if (!file) return null;

  const filename = makeFilename(file);
  const slug = categorySlug(category);
  const key = `media/${folder}/${slug}/${filename}`;

  await s3.send(new PutObjectCommand({
    Bucket: BUCKET,
    Key: key,
    Body: fs.createReadStream(file.path),
    ContentLength: file.size,
    ContentType: file.mimetype
  }));

  return `/media/${folder}/${slug}/${filename}`;
}

function getStorageKeyFromUrl(url) {
  if (!url) return null;

  const match = String(url).match(
    /^\/media\/(videos|posters)\/(?:([a-z0-9-]+)\/)?([a-zA-Z0-9-]+\.[a-zA-Z0-9]+)$/
  );

  if (!match) return null;

  return match[2]
    ? `media/${match[1]}/${match[2]}/${match[3]}`
    : `media/${match[1]}/${match[3]}`;
}

const storage = multer.diskStorage({
  destination: (req, file, cb) => cb(null, TEMP),
  filename: (req, file, cb) => cb(null, crypto.randomUUID())
});

const upload = multer({
  storage,
  limits: {
    fileSize: 2 * 1024 * 1024 * 1024,
    files: 2
  },
  fileFilter: (req, file, cb) => {
    if (file.fieldname === 'video') {
      return cb(null, [
        'video/mp4',
        'video/webm',
        'video/quicktime'
      ].includes(file.mimetype));
    }

    if (file.fieldname === 'poster') {
      return cb(null, [
        'image/jpeg',
        'image/png',
        'image/webp'
      ].includes(file.mimetype));
    }

    cb(null, false);
  }
});

// =====================================
// HEALTH
// =====================================

app.get('/health', (req, res) => {
  res.json({ status: 'ok' });
});

// =====================================
// SESSION / LOGIN STATUS
// =====================================

app.get('/api/me', (req, res) => {
  res.set('Cache-Control', 'no-store');

  if (req.session?.isAdmin) {
    return res.json({
      authenticated: true,
      role: 'admin',
      username: 'Shanto'
    });
  }

  if (req.session?.visitorId) {
    return res.json({
      authenticated: true,
      role: 'visitor',
      username: req.session.visitorUsername || null
    });
  }

  res.json({
    authenticated: false,
    role: null
  });
});

app.get('/api/status', async (req, res) => {
  try {
    const admin = await getAdmin();

    res.set('Cache-Control', 'no-store');

    res.json({
      setupComplete: !!admin,
      loggedIn: !!req.session?.isAdmin,
      visitorLoggedIn: !!req.session?.visitorId,
      visitorUsername: req.session?.visitorUsername || null
    });
  } catch (error) {
    console.error('Status error:', error);
    res.status(500).json({
      error: 'Storage connection failed.'
    });
  }
});

app.get('/api/visitor/status', (req, res) => {
  res.set('Cache-Control', 'no-store');

  res.json({
    loggedIn: !!req.session?.visitorId,
    username: req.session?.visitorUsername || null,
    isAdmin: !!req.session?.isAdmin
  });
});

// =====================================
// ADMIN FIRST-TIME SETUP
// =====================================

app.post('/api/setup', async (req, res) => {
  try {
    const existing = await getAdmin();

    if (existing) {
      return res.status(403).json({
        error: 'Admin account already exists.'
      });
    }

    const password = String(req.body.password || '');

    if (password.length < 12) {
      return res.status(400).json({
        error: 'Password must be at least 12 characters.'
      });
    }

    const hash = await bcrypt.hash(password, 12);

    await putJson(KEYS.admin, {
      username: 'Shanto',
      password: hash
    });

    req.session.regenerate(error => {
      if (error) {
        return res.status(500).json({
          error: 'Session could not be created.'
        });
      }

      req.session.isAdmin = true;

      req.session.save(saveError => {
        if (saveError) {
          return res.status(500).json({
            error: 'Could not save session.'
          });
        }

        res.json({ success: true, role: 'admin' });
      });
    });
  } catch (error) {
    console.error('Setup error:', error);
    res.status(500).json({
      error: 'Admin setup failed.'
    });
  }
});

// =====================================
// ADMIN LOGIN
// =====================================

app.post('/api/login', loginLimiter, async (req, res) => {
  try {
    const username = String(req.body.username || '');
    const password = String(req.body.password || '');
    const admin = await getAdmin();

    if (
      !admin ||
      username !== 'Shanto' ||
      !(await bcrypt.compare(password, admin.password))
    ) {
      return res.status(401).json({
        error: 'Incorrect username or password.'
      });
    }

    req.session.regenerate(error => {
      if (error) {
        return res.status(500).json({
          error: 'Login failed.'
        });
      }

      req.session.isAdmin = true;

      req.session.save(saveError => {
        if (saveError) {
          return res.status(500).json({
            error: 'Could not save login session.'
          });
        }

        res.json({ success: true, role: 'admin' });
      });
    });
  } catch (error) {
    console.error('Admin login error:', error);
    res.status(500).json({
      error: 'Login failed.'
    });
  }
});

// =====================================
// VISITOR LOGIN
// =====================================

app.post('/api/visitor/login', loginLimiter, async (req, res) => {
  try {
    const username = String(req.body.username || '').trim();
    const password = String(req.body.password || '');

    const visitors = await getVisitors();

    const visitor = visitors.find(
      item => item.username.toLowerCase() === username.toLowerCase()
    );

    if (
      !visitor ||
      visitor.active === false ||
      !(await bcrypt.compare(password, visitor.password))
    ) {
      return res.status(401).json({
        error: 'Incorrect username or password, or account disabled.'
      });
    }

    req.session.regenerate(error => {
      if (error) {
        return res.status(500).json({
          error: 'Login failed.'
        });
      }

      req.session.visitorId = visitor.id;
      req.session.visitorUsername = visitor.username;

      req.session.save(saveError => {
        if (saveError) {
          return res.status(500).json({
            error: 'Could not save login session.'
          });
        }

        res.json({
          success: true,
          role: 'visitor',
          username: visitor.username
        });
      });
    });
  } catch (error) {
    console.error('Visitor login error:', error);
    res.status(500).json({
      error: 'Visitor login failed.'
    });
  }
});

// =====================================
// ADMIN: VISITOR ACCOUNTS
// =====================================

app.get('/api/admin/visitors', requireAdmin, async (req, res) => {
  try {
    const visitors = await getVisitors();

    res.set('Cache-Control', 'no-store');

    res.json(visitors.map(visitor => ({
      id: visitor.id,
      username: visitor.username,
      active: visitor.active !== false,
      createdAt: visitor.createdAt
    })));
  } catch (error) {
    console.error('Visitor list error:', error);
    res.status(500).json({
      error: 'Could not load visitor accounts.'
    });
  }
});

app.post('/api/admin/visitors', requireAdmin, async (req, res) => {
  try {
    const username = String(req.body.username || '').trim();
    const password = String(req.body.password || '');

    if (!/^[a-zA-Z0-9_-]{3,30}$/.test(username)) {
      return res.status(400).json({
        error: 'Username must be 3-30 letters, numbers, _ or -.'
      });
    }

    if (password.length < 8 || password.length > 100) {
      return res.status(400).json({
        error: 'Password must be 8-100 characters.'
      });
    }

    const visitors = await getVisitors();

    if (visitors.some(
      item => item.username.toLowerCase() === username.toLowerCase()
    )) {
      return res.status(409).json({
        error: 'This username already exists.'
      });
    }

    const visitor = {
      id: crypto.randomUUID(),
      username,
      password: await bcrypt.hash(password, 12),
      active: true,
      createdAt: new Date().toISOString()
    };

    visitors.push(visitor);
    await saveVisitors(visitors);

    res.json({
      success: true,
      visitor: {
        id: visitor.id,
        username: visitor.username,
        active: visitor.active,
        createdAt: visitor.createdAt
      }
    });
  } catch (error) {
    console.error('Create visitor error:', error);
    res.status(500).json({
      error: 'Could not create visitor account.'
    });
  }
});

app.put('/api/admin/visitors/:id', requireAdmin, async (req, res) => {
  try {
    const visitors = await getVisitors();

    const visitor = visitors.find(
      item => item.id === req.params.id
    );

    if (!visitor) {
      return res.status(404).json({
        error: 'Visitor not found.'
      });
    }

    if (typeof req.body.active !== 'boolean') {
      return res.status(400).json({
        error: 'Invalid account status.'
      });
    }

    visitor.active = req.body.active;

    await saveVisitors(visitors);

    res.json({ success: true });
  } catch (error) {
    console.error('Update visitor error:', error);
    res.status(500).json({
      error: 'Could not update visitor account.'
    });
  }
});

app.delete('/api/admin/visitors/:id', requireAdmin, async (req, res) => {
  try {
    const visitors = await getVisitors();

    const updated = visitors.filter(
      item => item.id !== req.params.id
    );

    if (updated.length === visitors.length) {
      return res.status(404).json({
        error: 'Visitor not found.'
      });
    }

    await saveVisitors(updated);

    res.json({ success: true });
  } catch (error) {
    console.error('Delete visitor error:', error);
    res.status(500).json({
      error: 'Could not delete visitor account.'
    });
  }
});

// =====================================
// LOGOUT
// =====================================

app.post('/api/logout', (req, res) => {
  req.session.destroy(error => {
    if (error) {
      return res.status(500).json({
        error: 'Logout failed.'
      });
    }

    res.clearCookie('cineflix.sid');
    res.json({ success: true });
  });
});

app.post('/api/visitor/logout', (req, res) => {
  req.session.destroy(error => {
    if (error) {
      return res.status(500).json({
        error: 'Logout failed.'
      });
    }

    res.clearCookie('cineflix.sid');
    res.json({ success: true });
  });
});

// =====================================
// PUBLIC + ADMIN WEBSITE SETTINGS
// =====================================

app.get('/api/settings', async (req, res) => {
  try {
    res.set('Cache-Control', 'no-store');
    const settings = await getSettings();

    res.json({
      requireVisitorLogin: settings.requireVisitorLogin,
      customBannerHtml: settings.customBannerHtml
    });
  } catch (error) {
    console.error('Public settings error:', error);
    res.status(500).json({
      error: 'Could not load website settings.'
    });
  }
});

app.get('/api/admin/settings', requireAdmin, async (req, res) => {
  try {
    res.set('Cache-Control', 'no-store');
    const settings = await getSettings();
    res.json(settings);
  } catch (error) {
    console.error('Settings load error:', error);
    res.status(500).json({
      error: 'Could not load website settings.'
    });
  }
});

app.put('/api/admin/settings', requireAdmin, async (req, res) => {
  try {
    const current = await getSettings();

    const requireVisitorLogin =
      typeof req.body.requireVisitorLogin === 'boolean'
        ? req.body.requireVisitorLogin
        : current.requireVisitorLogin;

    const customBannerHtml =
      typeof req.body.customBannerHtml === 'string'
        ? req.body.customBannerHtml.slice(0, 15000)
        : current.customBannerHtml;

    const settings = {
      requireVisitorLogin,
      customBannerHtml
    };

    await saveSettings(settings);

    res.json({
      success: true,
      ...settings,
      message: 'Website settings saved successfully.'
    });
  } catch (error) {
    console.error('Settings save error:', error);
    res.status(500).json({
      error: 'Could not save website settings.'
    });
  }
});

// =====================================
// ADMIN: ANALYTICS API
// =====================================

app.get('/api/admin/analytics', requireAdmin, async (req, res) => {
  try {
    res.set('Cache-Control', 'no-store');

    const [movies, visitors, analytics] = await Promise.all([
      getMovies(),
      getVisitors(),
      getAnalytics()
    ]);

    const movieStats = movies.map(movie => ({
      id: movie.id,
      title: movie.title,
      views: analytics.movies[movie.id]?.views || 0,
      lastViewed: analytics.movies[movie.id]?.lastViewed || null
    }));

    movieStats.sort((a, b) => b.views - a.views);

    res.json({
      totalMovies: movies.length,
      totalVisitors: visitors.length,
      totalViews: analytics.totalViews,
      topMovies: movieStats.slice(0, 10),
      recentActivity: analytics.recentActivity
    });
  } catch (error) {
    console.error('Analytics error:', error);
    res.status(500).json({
      error: 'Could not load analytics.'
    });
  }
});

// =====================================
// CATEGORIES API
// =====================================

app.get('/api/categories', async (req, res) => {
  try {
    res.set('Cache-Control', 'no-store');
    res.json(await getCategories());
  } catch (error) {
    console.error('Categories error:', error);
    res.status(500).json({
      error: 'Could not load categories.'
    });
  }
});

app.post('/api/categories', requireAdmin, async (req, res) => {
  try {
    const name = String(req.body.name || '').trim();

    if (
      !name ||
      name.length > 40 ||
      !/^[\p{L}\p{N} _-]+$/u.test(name)
    ) {
      return res.status(400).json({
        error: 'Invalid category name.'
      });
    }

    const categories = await getCategories();

    if (categories.some(
      item => item.toLowerCase() === name.toLowerCase()
    )) {
      return res.status(409).json({
        error: 'This category already exists.'
      });
    }

    categories.push(name);
    await saveCategories(categories);

    res.json({
      success: true,
      category: name,
      categories
    });
  } catch (error) {
    console.error('Create category error:', error);
    res.status(500).json({
      error: 'Could not create category.'
    });
  }
});

app.put('/api/categories', requireAdmin, async (req, res) => {
  try {
    const oldName = String(req.body.oldName || '').trim();
    const newName = String(req.body.newName || '').trim();

    if (
      !oldName ||
      !newName ||
      newName.length > 40 ||
      !/^[\p{L}\p{N} _-]+$/u.test(newName)
    ) {
      return res.status(400).json({
        error: 'Invalid category name.'
      });
    }

    const categories = await getCategories();

    if (!categories.some(
      item => item.toLowerCase() === oldName.toLowerCase()
    )) {
      return res.status(404).json({
        error: 'Category not found.'
      });
    }

    if (categories.some(
      item => item.toLowerCase() === newName.toLowerCase()
    )) {
      return res.status(409).json({
        error: 'That category already exists.'
      });
    }

    if (oldName.toLowerCase() === 'other') {
      return res.status(400).json({
        error: 'The Other category cannot be renamed.'
      });
    }

    const updatedCategories = categories.map(item =>
      item.toLowerCase() === oldName.toLowerCase()
        ? newName
        : item
    );

    const movies = await getMovies();

    for (const movie of movies) {
      if (
        String(movie.category || movie.genre || '').toLowerCase() ===
        oldName.toLowerCase()
      ) {
        movie.category = newName;
        movie.genre = newName;
      }
    }

    await saveCategories(updatedCategories);
    await saveMovies(movies);

    res.json({
      success: true,
      categories: updatedCategories
    });
  } catch (error) {
    console.error('Rename category error:', error);
    res.status(500).json({
      error: 'Could not rename category.'
    });
  }
});

app.delete('/api/categories', requireAdmin, async (req, res) => {
  try {
    const name = String(req.body.name || '').trim();

    if (!name || name.toLowerCase() === 'other') {
      return res.status(400).json({
        error: 'This category cannot be deleted.'
      });
    }

    const categories = await getCategories();

    if (!categories.some(
      item => item.toLowerCase() === name.toLowerCase()
    )) {
      return res.status(404).json({
        error: 'Category not found.'
      });
    }

    const movies = await getMovies();

    const used = movies.some(
      movie => String(
        movie.category || movie.genre || ''
      ).toLowerCase() === name.toLowerCase()
    );

    if (used) {
      return res.status(400).json({
        error: 'This category contains movies. Move or delete those movies first.'
      });
    }

    const updated = categories.filter(
      item => item.toLowerCase() !== name.toLowerCase()
    );

    await saveCategories(updated);

    res.json({
      success: true,
      categories: updated
    });
  } catch (error) {
    console.error('Delete category error:', error);
    res.status(500).json({
      error: 'Could not delete category.'
    });
  }
});

// =====================================
// MOVIE LIST (HONORS VISITOR LOGIN GATE)
// =====================================

app.get('/api/movies', async (req, res) => {
  try {
    res.set('Cache-Control', 'no-store');

    const settings = await getSettings();

    if (
      settings.requireVisitorLogin &&
      !req.session?.isAdmin &&
      !req.session?.visitorId
    ) {
      return res.status(401).json({
        error: 'Please log in to watch videos.'
      });
    }

    const movies = await getMovies();

    res.json(movies.map(movie => ({
      ...movie,
      category: movie.category || movie.genre || 'Other'
    })));
  } catch (error) {
    console.error('Movie list error:', error);
    res.status(500).json({
      error: 'Could not load movies.'
    });
  }
});

// =====================================
// UPLOAD MOVIE
// =====================================

app.post(
  '/api/movies',
  requireAdmin,
  upload.fields([
    { name: 'video', maxCount: 1 },
    { name: 'poster', maxCount: 1 }
  ]),
  async (req, res) => {
    const video = req.files?.video?.[0];
    const poster = req.files?.poster?.[0];

    try {
      if (!video) {
        return res.status(400).json({
          error: 'Please select a valid video file.'
        });
      }

      const title = String(req.body.title || '').trim();

      if (!title || title.length > 100) {
        return res.status(400).json({
          error: 'Please enter a valid movie title.'
        });
      }

      const category = await cleanCategory(
        req.body.category || req.body.genre
      );

      const videoUrl = await uploadToStorage(video, 'videos', category);
      const posterUrl = await uploadToStorage(poster, 'posters', category);

      const movies = await getMovies();

      const movie = {
        id: crypto.randomUUID(),
        title,
        category,
        genre: category,
        description: String(req.body.description || '').slice(0, 1000),
        videoUrl,
        posterUrl,
        createdAt: new Date().toISOString()
      };

      movies.unshift(movie);
      await saveMovies(movies);

      res.json({
        success: true,
        movie
      });
    } catch (error) {
      console.error('Upload error:', error);
      res.status(500).json({
        error: 'Movie upload failed. Please try again.'
      });
    } finally {
      cleanFile(video);
      cleanFile(poster);
    }
  }
);

// =====================================
// EDIT MOVIE
// =====================================

app.put(
  '/api/movies/:id',
  requireAdmin,
  upload.fields([{ name: 'poster', maxCount: 1 }]),
  async (req, res) => {
    const poster = req.files?.poster?.[0];

    try {
      const movies = await getMovies();

      const index = movies.findIndex(
        movie => movie.id === req.params.id
      );

      if (index === -1) {
        return res.status(404).json({
          error: 'Movie not found.'
        });
      }

      const movie = movies[index];
      const title = String(req.body.title || '').trim();

      if (!title || title.length > 100) {
        return res.status(400).json({
          error: 'Please enter a valid movie title.'
        });
      }

      const category = await cleanCategory(
        req.body.category || req.body.genre || movie.category
      );

      movie.title = title;
      movie.category = category;
      movie.genre = category;
      movie.description = String(req.body.description || '').slice(0, 1000);

      let oldPoster = null;

      if (poster) {
        const newPosterUrl = await uploadToStorage(poster, 'posters', category);
        oldPoster = movie.posterUrl;
        movie.posterUrl = newPosterUrl;
      }

      movie.updatedAt = new Date().toISOString();

      await saveMovies(movies);

      if (oldPoster) {
        const oldKey = getStorageKeyFromUrl(oldPoster);

        if (oldKey) {
          await s3.send(new DeleteObjectCommand({
            Bucket: BUCKET,
            Key: oldKey
          })).catch(console.error);
        }
      }

      res.json({
        success: true,
        movie
      });
    } catch (error) {
      console.error('Edit movie error:', error);
      res.status(500).json({
        error: 'Could not update movie.'
      });
    } finally {
      cleanFile(poster);
    }
  }
);

// =====================================
// DELETE MOVIE
// =====================================

app.delete('/api/movies/:id', requireAdmin, async (req, res) => {
  try {
    const movies = await getMovies();

    const movie = movies.find(
      item => item.id === req.params.id
    );

    if (!movie) {
      return res.status(404).json({
        error: 'Movie not found.'
      });
    }

    await saveMovies(
      movies.filter(item => item.id !== req.params.id)
    );

    for (const url of [movie.videoUrl, movie.posterUrl]) {
      const key = getStorageKeyFromUrl(url);

      if (key) {
        await s3.send(new DeleteObjectCommand({
          Bucket: BUCKET,
          Key: key
        })).catch(error => {
          console.error('Media delete error:', error);
        });
      }
    }

    res.json({ success: true });
  } catch (error) {
    console.error('Delete movie error:', error);
    res.status(500).json({
      error: 'Could not delete movie.'
    });
  }
});

// =====================================
// PRIVATE VIDEO / PUBLIC POSTER STREAM
// WITH ANALYTICS VIEW TRACKING
// =====================================

app.get('/media/:type/*', async (req, res) => {
  try {
    const type = req.params.type;
    const parts = String(req.params[0] || '').split('/');

    if (!['videos', 'posters'].includes(type)) {
      return res.sendStatus(404);
    }

    if (type === 'videos') {
      const settings = await getSettings();

      if (settings.requireVisitorLogin) {
        if (!req.session?.isAdmin && !req.session?.visitorId) {
          return res.status(401).send(
            'Please log in to watch videos.'
          );
        }

        if (req.session?.visitorId) {
          const visitors = await getVisitors();

          const visitor = visitors.find(
            item => item.id === req.session.visitorId
          );

          if (!visitor || visitor.active === false) {
            req.session.destroy(() => {});

            return res.status(401).send(
              'Visitor account is disabled.'
            );
          }
        }
      }
    }

    let category = null;
    let filename = null;

    if (parts.length === 1) {
      filename = parts[0];
    } else if (parts.length === 2) {
      category = parts[0];
      filename = parts[1];
    } else {
      return res.sendStatus(404);
    }

    if (category && !/^[a-z0-9-]{1,40}$/.test(category)) {
      return res.sendStatus(404);
    }

    if (!/^[a-zA-Z0-9-]+\.[a-zA-Z0-9]+$/.test(filename)) {
      return res.sendStatus(404);
    }

    const key = category
      ? `media/${type}/${category}/${filename}`
      : `media/${type}/${filename}`;

    if (type === 'videos') {
      try {
        const videoUrl = `/media/videos/${parts.join('/')}`;
        const movies = await getMovies();
        const movie = movies.find(item => item.videoUrl === videoUrl);

        if (movie) {
          if (!req.session.analyticsViews) {
            req.session.analyticsViews = {};
          }

          if (!req.session.analyticsViews[movie.id]) {
            req.session.analyticsViews[movie.id] = true;
            await recordMovieView(movie);
          }
        }
      } catch (analyticsError) {
        console.error('View tracking error:', analyticsError);
      }
    }

    const range = req.headers.range;

    const result = await s3.send(new GetObjectCommand({
      Bucket: BUCKET,
      Key: key,
      ...(range ? { Range: range } : {})
    }));

    if (result.ContentType) {
      res.set('Content-Type', result.ContentType);
    }

    res.set('Accept-Ranges', 'bytes');

    res.set(
      'Cache-Control',
      type === 'videos' ? 'private, no-store' : 'public, max-age=86400'
    );

    if (result.ContentLength !== undefined) {
      res.set('Content-Length', String(result.ContentLength));
    }

    if (result.ContentRange) {
      res.status(206);
      res.set('Content-Range', result.ContentRange);
    }

    result.Body.on('error', error => {
      console.error('Stream error:', error);

      if (!res.headersSent) {
        res.sendStatus(500);
      } else {
        res.destroy(error);
      }
    });

    result.Body.pipe(res);
  } catch (error) {
    if (isMissing(error)) {
      return res.sendStatus(404);
    }

    if (error.$metadata?.httpStatusCode === 416) {
      return res.status(416).end();
    }

    console.error('Media error:', error);

    if (!res.headersSent) {
      res.sendStatus(500);
    }
  }
});

// =====================================
// TEMPORARY PATH DIAGNOSTIC
// =====================================

app.get('/api/debug-paths', (req, res) => {
  let publicFiles = [];
  try {
    publicFiles = fs.readdirSync(PUBLIC_DIR);
  } catch (err) {
    publicFiles = [err.message];
  }
  res.json({
    cwd: process.cwd(),
    root: ROOT,
    publicDir: PUBLIC_DIR,
    publicExists: fs.existsSync(PUBLIC_DIR),
    publicFiles
  });
});

// =====================================
// START SERVER
// =====================================

app.listen(PORT, () => {
  console.log(`CineFlix running on port ${PORT}`);
});
