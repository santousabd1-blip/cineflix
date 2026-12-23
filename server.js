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
const TEMP = '/tmp/cineflix-uploads';
const GALLERY_TEMP = '/tmp/cineflix-gallery';
const SLIDER_TEMP = '/tmp/cineflix-slider';

fs.mkdirSync(TEMP, { recursive: true });
fs.mkdirSync(GALLERY_TEMP, { recursive: true });
fs.mkdirSync(SLIDER_TEMP, { recursive: true });

if (
  !process.env.AWS_ACCESS_KEY_ID ||
  !process.env.AWS_SECRET_ACCESS_KEY ||
  !process.env.AWS_ENDPOINT_URL_S3 ||
  !process.env.S3_BUCKET ||
  !process.env.SESSION_SECRET
) {
  throw new Error('Required environment variables are missing.');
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
  site: 'cineflix/site.json',
  admin: 'cineflix/admin.json',
  categories: 'cineflix/categories.json',
  visitors: 'cineflix/visitors.json',
  settings: 'cineflix/settings.json',
  gallery: 'cineflix/gallery.json'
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

// Explicit login page routes (serve public/visitor-login.html)
app.get('/visitor-login.html', (req, res) => {
  res.sendFile(path.join(ROOT, 'public', 'visitor-login.html'));
});

app.get('/visitor.html', (req, res) => {
  res.sendFile(path.join(ROOT, 'public', 'visitor-login.html'));
});

app.use(express.static(path.join(ROOT, 'public')));

const loginLimiter = rateLimit({
  windowMs: 15 * 60 * 1000,
  limit: 10,
  standardHeaders: 'draft-7',
  legacyHeaders: false,
  message: { error: 'Too many login attempts. Try again later.' }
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

    const text = await result.Body.transformToString();
    return JSON.parse(text);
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

async function getGallery() {
  const data = await getJson(KEYS.gallery, { folders: {} });
  return data && typeof data.folders === 'object' ? data.folders : {};
}

async function saveGallery(folders) {
  await putJson(KEYS.gallery, { folders });
}

async function getAdmin() {
  return getJson(KEYS.admin, null);
}

async function getVisitors() {
  const data = await getJson(KEYS.visitors, { visitors: [] });
  return Array.isArray(data.visitors) ? data.visitors : [];
}

async function saveVisitors(visitors) {
  await putJson(KEYS.visitors, { visitors });
}

function publicVisitor(visitor) {
  return {
    id: visitor.id,
    username: visitor.username,
    active: visitor.active !== false,
    createdAt: visitor.createdAt
  };
}

function normalizeInterval(value) {
  const n = Number(value);
  if (!Number.isFinite(n)) return 5000;
  return Math.min(30000, Math.max(1500, n));
}

function normalizeSliderMode(mode) {
  const m = String(mode || 'both').trim().toLowerCase();
  return ['category', 'custom', 'both'].includes(m) ? m : 'both';
}

function sanitizeSliderSlides(list) {
  if (!Array.isArray(list)) return [];
  return list
    .filter(item => item && typeof item.imageUrl === 'string' && item.imageUrl.trim())
    .slice(0, 20)
    .map(item => ({
      id: String(item.id || crypto.randomUUID()),
      title: String(item.title || 'Featured').trim().slice(0, 100) || 'Featured',
      category: String(item.category || 'Custom').trim().slice(0, 40) || 'Custom',
      description: String(item.description || '').trim().slice(0, 300),
      imageUrl: String(item.imageUrl).trim(),
      createdAt: String(item.createdAt || new Date().toISOString())
    }));
}

async function getSettings() {
  const data = await getJson(KEYS.settings, {
    requireVisitorLogin: true,
    customBannerHtml: '',
    sliderCategory: 'All',
    sliderIntervalMs: 5000,
    sliderMode: 'both',
    sliderSlides: []
  });

  return {
    requireVisitorLogin: data.requireVisitorLogin !== false,
    customBannerHtml: String(data.customBannerHtml || ''),
    sliderCategory: String(data.sliderCategory || 'All').trim() || 'All',
    sliderIntervalMs: normalizeInterval(data.sliderIntervalMs),
    sliderMode: normalizeSliderMode(data.sliderMode),
    sliderSlides: sanitizeSliderSlides(data.sliderSlides)
  };
}

async function saveSettings(settings) {
  await putJson(KEYS.settings, settings);
}

async function getCategories() {
  const saved = await getJson(KEYS.categories, null);

  if (
    saved &&
    !Array.isArray(saved) &&
    Array.isArray(saved.categories)
  ) {
    return saved.categories;
  }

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
  await putJson(KEYS.categories, { categories });
}

async function cleanCategory(value) {
  const name = String(value || 'Other').trim();
  const categories = await getCategories();

  return categories.find(
    item => item.toLowerCase() === name.toLowerCase()
  ) || 'Other';
}

function validCategoryName(name) {
  return (
    name.length >= 1 &&
    name.length <= 40 &&
    /^[\p{L}\p{N} _-]+$/u.test(name)
  );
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
    return 'category-' + crypto
      .createHash('sha256')
      .update(name)
      .digest('hex')
      .slice(0, 10);
  }

  return slug;
}

function requireAdmin(req, res, next) {
  if (!req.session || !req.session.isAdmin) {
    return res.status(401).json({
      error: 'Please log in first.'
    });
  }

  next();
}

function cleanFile(file) {
  if (file && file.path) {
    fs.promises.unlink(file.path).catch(() => {});
  }
}

function makeFilename(file) {
  return crypto.randomUUID() +
    path.extname(file.originalname).toLowerCase();
}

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
    /^\/media\/(videos|posters|gallery)\/(?:([a-z0-9-]+)\/)?([a-zA-Z0-9-]+\.[a-zA-Z0-9]+)$/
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

const galleryUpload = multer({
  storage: multer.diskStorage({
    destination: (req, file, cb) => cb(null, GALLERY_TEMP),
    filename: (req, file, cb) => cb(null, crypto.randomUUID())
  }),
  limits: {
    fileSize: 25 * 1024 * 1024,
    files: 20
  },
  fileFilter: (req, file, cb) => {
    cb(null, [
      'image/jpeg',
      'image/png',
      'image/webp',
      'image/gif'
    ].includes(file.mimetype));
  }
});

const sliderUpload = multer({
  storage: multer.diskStorage({
    destination: (req, file, cb) => cb(null, SLIDER_TEMP),
    filename: (req, file, cb) => cb(null, crypto.randomUUID())
  }),
  limits: {
    fileSize: 15 * 1024 * 1024,
    files: 1
  },
  fileFilter: (req, file, cb) => {
    cb(null, [
      'image/jpeg',
      'image/png',
      'image/webp',
      'image/gif'
    ].includes(file.mimetype));
  }
});

// Health
app.get('/health', (req, res) => {
  res.json({ status: 'ok' });
});

// Public settings (home page banner & slider)
app.get('/api/settings', async (req, res) => {
  try {
    res.set('Cache-Control', 'no-store');
    const settings = await getSettings();
    res.json({
      requireVisitorLogin: settings.requireVisitorLogin,
      customBannerHtml: settings.customBannerHtml,
      sliderCategory: settings.sliderCategory,
      sliderIntervalMs: settings.sliderIntervalMs,
      sliderMode: settings.sliderMode,
      sliderSlides: settings.sliderSlides
    });
  } catch (error) {
    console.error('Public settings error:', error);
    res.status(500).json({ error: 'Could not load settings.' });
  }
});

// Current session check
app.get('/api/me', async (req, res) => {
  try {
    if (req.session?.isAdmin) {
      return res.json({ authenticated: true, role: 'admin' });
    }

    if (req.session?.visitorId) {
      const visitors = await getVisitors();
      const visitor = visitors.find(v => v.id === req.session.visitorId);

      if (visitor && visitor.active !== false) {
        return res.json({
          authenticated: true,
          role: 'visitor',
          visitor: publicVisitor(visitor)
        });
      }

      req.session.visitorId = null;
    }

    res.json({ authenticated: false, role: null });
  } catch (error) {
    console.error('Me error:', error);
    res.status(500).json({ error: 'Could not check session.' });
  }
});

// Unified login: checks Admin first, then Visitor
app.post('/api/auth/login', loginLimiter, async (req, res) => {
  try {
    const username = String(req.body.username || '').trim();
    const password = String(req.body.password || '');

    if (!username || !password) {
      return res.status(400).json({
        error: 'Username and password are required.'
      });
    }

    const admin = await getAdmin();
    if (
      admin &&
      username === 'Shanto' &&
      (await bcrypt.compare(password, admin.password))
    ) {
      return req.session.regenerate(err => {
        if (err) return res.status(500).json({ error: 'Login failed.' });
        req.session.isAdmin = true;
        req.session.visitorId = null;
        req.session.save(saveErr => {
          if (saveErr) {
            return res.status(500).json({ error: 'Could not save login session.' });
          }
          res.json({ success: true, role: 'admin', redirect: '/admin.html' });
        });
      });
    }

    const visitors = await getVisitors();
    const visitor = visitors.find(
      item => item.username.toLowerCase() === username.toLowerCase()
    );

    if (
      visitor &&
      visitor.active !== false &&
      (await bcrypt.compare(password, visitor.password))
    ) {
      return req.session.regenerate(err => {
        if (err) return res.status(500).json({ error: 'Login failed.' });
        req.session.visitorId = visitor.id;
        req.session.isAdmin = false;
        req.session.save(saveErr => {
          if (saveErr) {
            return res.status(500).json({ error: 'Could not save login session.' });
          }
          res.json({
            success: true,
            role: 'visitor',
            visitor: publicVisitor(visitor)
          });
        });
      });
    }

    return res.status(401).json({ error: 'Incorrect username or password.' });
  } catch (error) {
    console.error('Unified login error:', error);
    res.status(500).json({ error: 'Login failed.' });
  }
});

// Categories
app.get('/api/categories', async (req, res) => {
  try {
    res.set('Cache-Control', 'no-store');
    res.json(await getCategories());
  } catch (error) {
    console.error('Categories error:', error);
    res.status(500).json({ error: 'Could not load categories.' });
  }
});

app.post('/api/categories', requireAdmin, async (req, res) => {
  try {
    const name = String(req.body.name || '').trim();

    if (!validCategoryName(name)) {
      return res.status(400).json({
        error: 'Category name must be 1 to 40 valid characters.'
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

    res.json({ success: true, category: name, categories });
  } catch (error) {
    console.error('Create category error:', error);
    res.status(500).json({ error: 'Could not create category.' });
  }
});

app.put('/api/categories', requireAdmin, async (req, res) => {
  try {
    const oldName = String(req.body.oldName || '').trim();
    const newName = String(req.body.newName || '').trim();

    if (
      !validCategoryName(oldName) ||
      !validCategoryName(newName)
    ) {
      return res.status(400).json({
        error: 'Category names must be 1 to 40 valid characters.'
      });
    }

    if (oldName.toLowerCase() === 'other') {
      return res.status(400).json({
        error: 'The Other category cannot be renamed.'
      });
    }

    const categories = await getCategories();

    const oldCategory = categories.find(
      item => item.toLowerCase() === oldName.toLowerCase()
    );

    if (!oldCategory) {
      return res.status(404).json({ error: 'Category not found.' });
    }

    if (categories.some(
      item => item.toLowerCase() === newName.toLowerCase()
    )) {
      return res.status(409).json({
        error: 'This category name already exists.'
      });
    }

    const updatedCategories = categories.map(
      item => item === oldCategory ? newName : item
    );

    const movies = await getMovies();

    for (const movie of movies) {
      const category = movie.category || movie.genre || 'Other';

      if (category.toLowerCase() === oldCategory.toLowerCase()) {
        movie.category = newName;
        movie.genre = newName;
      }
    }

    await saveMovies(movies);
    await saveCategories(updatedCategories);

    res.json({ success: true, categories: updatedCategories });
  } catch (error) {
    console.error('Rename category error:', error);
    res.status(500).json({ error: 'Could not rename category.' });
  }
});

app.delete('/api/categories', requireAdmin, async (req, res) => {
  try {
    const name = String(req.body.name || '').trim();

    if (!name) {
      return res.status(400).json({
        error: 'Category name is required.'
      });
    }

    if (name.toLowerCase() === 'other') {
      return res.status(400).json({
        error: 'The Other category cannot be deleted.'
      });
    }

    const categories = await getCategories();

    const category = categories.find(
      item => item.toLowerCase() === name.toLowerCase()
    );

    if (!category) {
      return res.status(404).json({ error: 'Category not found.' });
    }

    const movies = await getMovies();

    const hasMovies = movies.some(movie => {
      const movieCategory = movie.category || movie.genre || 'Other';
      return movieCategory.toLowerCase() === category.toLowerCase();
    });

    if (hasMovies) {
      return res.status(409).json({
        error: 'This category has movies. Move or delete those movies first.'
      });
    }

    const updatedCategories = categories.filter(
      item => item !== category
    );

    await saveCategories(updatedCategories);

    res.json({ success: true, categories: updatedCategories });
  } catch (error) {
    console.error('Delete category error:', error);
    res.status(500).json({ error: 'Could not delete category.' });
  }
});

// Gallery APIs (folder-by-folder in S3/Tigris; does NOT include sliderSlides)
app.get('/api/gallery', async (req, res) => {
  try {
    res.set('Cache-Control', 'no-store');
    res.json({ folders: await getGallery() });
  } catch (error) {
    console.error('Gallery load error:', error);
    res.status(500).json({ error: 'Could not load gallery.' });
  }
});

app.post('/api/gallery/folders', requireAdmin, async (req, res) => {
  try {
    const folder = String(req.body.folder || '').trim();

    if (!validCategoryName(folder)) {
      return res.status(400).json({ error: 'Invalid folder name.' });
    }

    const folders = await getGallery();
    if (!folders[folder]) {
      folders[folder] = [];
      await saveGallery(folders);
    }

    res.json({ success: true, folder, folders });
  } catch (error) {
    console.error('Create gallery folder error:', error);
    res.status(500).json({ error: 'Could not create folder.' });
  }
});

app.post(
  '/api/gallery/upload',
  requireAdmin,
  galleryUpload.array('photos', 20),
  async (req, res) => {
    const files = req.files || [];

    try {
      const folder = String(req.body.folder || 'General').trim();

      if (!validCategoryName(folder)) {
        return res.status(400).json({ error: 'Invalid folder name.' });
      }

      if (!files.length) {
        return res.status(400).json({ error: 'Select at least one photo.' });
      }

      const slug = categorySlug(folder);
      const folders = await getGallery();
      if (!folders[folder]) folders[folder] = [];

      for (const file of files) {
        const filename = makeFilename(file);
        const key = `media/gallery/${slug}/${filename}`;

        await s3.send(new PutObjectCommand({
          Bucket: BUCKET,
          Key: key,
          Body: fs.createReadStream(file.path),
          ContentLength: file.size,
          ContentType: file.mimetype
        }));

        folders[folder].unshift({
          id: crypto.randomUUID(),
          name: file.originalname,
          url: `/media/gallery/${slug}/${filename}`,
          createdAt: new Date().toISOString()
        });
      }

      await saveGallery(folders);
      res.json({ success: true, folder, uploaded: files.length, folders });
    } catch (error) {
      console.error('Gallery upload error:', error);
      res.status(500).json({ error: 'Photo upload failed.' });
    } finally {
      files.forEach(cleanFile);
    }
  }
);

app.delete('/api/gallery/photos/:folder/:id', requireAdmin, async (req, res) => {
  try {
    const { folder, id } = req.params;
    const folders = await getGallery();
    const list = folders[folder];

    if (!Array.isArray(list)) {
      return res.status(404).json({ error: 'Folder not found.' });
    }

    const target = list.find(item => item.id === id);
    if (!target) {
      return res.status(404).json({ error: 'Photo not found.' });
    }

    folders[folder] = list.filter(item => item.id !== id);
    await saveGallery(folders);

    const key = getStorageKeyFromUrl(target.url);
    if (key) {
      await s3.send(new DeleteObjectCommand({
        Bucket: BUCKET,
        Key: key
      })).catch(console.error);
    }

    res.json({ success: true });
  } catch (error) {
    console.error('Delete photo error:', error);
    res.status(500).json({ error: 'Could not delete photo.' });
  }
});

// Admin status
app.get('/api/status', async (req, res) => {
  try {
    const admin = await getAdmin();

    res.json({
      setupComplete: !!admin,
      loggedIn: !!req.session.isAdmin
    });
  } catch (error) {
    console.error('Status error:', error);
    res.status(500).json({ error: 'Storage connection failed.' });
  }
});

// First-time admin setup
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

    req.session.isAdmin = true;

    req.session.save(error => {
      if (error) {
        return res.status(500).json({
          error: 'Session could not be saved.'
        });
      }

      res.json({ success: true });
    });
  } catch (error) {
    console.error('Setup error:', error);
    res.status(500).json({ error: 'Admin setup failed.' });
  }
});

// Admin login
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
        return res.status(500).json({ error: 'Login failed.' });
      }

      req.session.isAdmin = true;

      req.session.save(saveError => {
        if (saveError) {
          return res.status(500).json({
            error: 'Could not save login session.'
          });
        }

        res.json({ success: true });
      });
    });
  } catch (error) {
    console.error('Login error:', error);
    res.status(500).json({ error: 'Login failed.' });
  }
});

// Admin logout
app.post('/api/logout', (req, res) => {
  req.session.destroy(error => {
    if (error) {
      return res.status(500).json({ error: 'Logout failed.' });
    }

    res.clearCookie('cineflix.sid');
    res.json({ success: true });
  });
});

// Visitor login
app.post('/api/visitor/login', loginLimiter, async (req, res) => {
  try {
    const username = String(req.body.username || '').trim();
    const password = String(req.body.password || '');

    if (!username || !password) {
      return res.status(400).json({
        error: 'Username and password are required.'
      });
    }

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
        error: 'Incorrect login details or account disabled.'
      });
    }

    req.session.regenerate(error => {
      if (error) {
        return res.status(500).json({ error: 'Login failed.' });
      }

      req.session.visitorId = visitor.id;

      req.session.save(saveError => {
        if (saveError) {
          return res.status(500).json({
            error: 'Could not save login session.'
          });
        }

        res.json({
          success: true,
          visitor: publicVisitor(visitor)
        });
      });
    });
  } catch (error) {
    console.error('Visitor login error:', error);
    res.status(500).json({ error: 'Visitor login failed.' });
  }
});

// Visitor login status
app.get('/api/visitor/status', async (req, res) => {
  try {
    if (req.session.isAdmin) {
      return res.json({ loggedIn: true, isAdmin: true });
    }

    if (!req.session.visitorId) {
      return res.json({ loggedIn: false });
    }

    const visitors = await getVisitors();
    const visitor = visitors.find(
      item => item.id === req.session.visitorId
    );

    if (!visitor || visitor.active === false) {
      req.session.visitorId = null;
      return res.json({ loggedIn: false });
    }

    res.json({
      loggedIn: true,
      isAdmin: false,
      visitor: publicVisitor(visitor)
    });
  } catch (error) {
    console.error('Visitor status error:', error);
    res.status(500).json({ error: 'Could not check visitor status.' });
  }
});

// Visitor logout
app.post('/api/visitor/logout', (req, res) => {
  req.session.destroy(error => {
    if (error) {
      return res.status(500).json({ error: 'Logout failed.' });
    }

    res.clearCookie('cineflix.sid');
    res.json({ success: true });
  });
});

// Admin: get visitor accounts
app.get('/api/admin/visitors', requireAdmin, async (req, res) => {
  try {
    const visitors = await getVisitors();
    res.set('Cache-Control', 'no-store');
    res.json(visitors.map(publicVisitor));
  } catch (error) {
    console.error('Get visitors error:', error);
    res.status(500).json({ error: 'Could not load visitors.' });
  }
});

// Admin: create visitor account
app.post('/api/admin/visitors', requireAdmin, async (req, res) => {
  try {
    const username = String(req.body.username || '').trim();
    const password = String(req.body.password || '');

    if (!/^[a-zA-Z0-9_-]{3,30}$/.test(username)) {
      return res.status(400).json({
        error: 'Username must be 3 to 30 letters, numbers, _ or -.'
      });
    }

    if (password.length < 8 || password.length > 128) {
      return res.status(400).json({
        error: 'Password must be 8 to 128 characters.'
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
      visitor: publicVisitor(visitor)
    });
  } catch (error) {
    console.error('Create visitor error:', error);
    res.status(500).json({ error: 'Could not create visitor.' });
  }
});

// Admin: update visitor account
app.put('/api/admin/visitors/:id', requireAdmin, async (req, res) => {
  try {
    const visitors = await getVisitors();
    const visitor = visitors.find(
      item => item.id === req.params.id
    );

    if (!visitor) {
      return res.status(404).json({ error: 'Visitor not found.' });
    }

    if (typeof req.body.active === 'boolean') {
      visitor.active = req.body.active;
    }

    if (req.body.password !== undefined) {
      const password = String(req.body.password);

      if (password.length < 8 || password.length > 128) {
        return res.status(400).json({
          error: 'Password must be 8 to 128 characters.'
        });
      }

      visitor.password = await bcrypt.hash(password, 12);
    }

    await saveVisitors(visitors);

    res.json({
      success: true,
      visitor: publicVisitor(visitor)
    });
  } catch (error) {
    console.error('Update visitor error:', error);
    res.status(500).json({ error: 'Could not update visitor.' });
  }
});

// Admin: delete visitor account
app.delete('/api/admin/visitors/:id', requireAdmin, async (req, res) => {
  try {
    const visitors = await getVisitors();
    const updated = visitors.filter(
      item => item.id !== req.params.id
    );

    if (updated.length === visitors.length) {
      return res.status(404).json({ error: 'Visitor not found.' });
    }

    await saveVisitors(updated);
    res.json({ success: true });
  } catch (error) {
    console.error('Delete visitor error:', error);
    res.status(500).json({ error: 'Could not delete visitor.' });
  }
});

// Admin: get settings
app.get('/api/admin/settings', requireAdmin, async (req, res) => {
  try {
    res.set('Cache-Control', 'no-store');
    res.json(await getSettings());
  } catch (error) {
    console.error('Settings error:', error);
    res.status(500).json({ error: 'Could not load settings.' });
  }
});

// Admin: update settings
app.put('/api/admin/settings', requireAdmin, async (req, res) => {
  try {
    if (typeof req.body.requireVisitorLogin !== 'boolean') {
      return res.status(400).json({
        error: 'A valid login setting is required.'
      });
    }

    const current = await getSettings();
    const settings = {
      requireVisitorLogin: req.body.requireVisitorLogin,
      customBannerHtml: req.body.customBannerHtml !== undefined
        ? String(req.body.customBannerHtml ?? '').slice(0, 50000)
        : current.customBannerHtml,
      sliderCategory: req.body.sliderCategory !== undefined
        ? (String(req.body.sliderCategory || 'All').trim().slice(0, 40) || 'All')
        : current.sliderCategory,
      sliderIntervalMs: req.body.sliderIntervalMs !== undefined
        ? normalizeInterval(req.body.sliderIntervalMs)
        : current.sliderIntervalMs,
      sliderMode: req.body.sliderMode !== undefined
        ? normalizeSliderMode(req.body.sliderMode)
        : current.sliderMode,
      sliderSlides: current.sliderSlides
    };

    await saveSettings(settings);

    res.json({ success: true, ...settings });
  } catch (error) {
    console.error('Settings update error:', error);
    res.status(500).json({ error: 'Could not save settings.' });
  }
});

// Admin: upload slider-only image (stored in settings.sliderSlides, NOT in gallery.json)
app.post(
  '/api/admin/slider/upload',
  requireAdmin,
  sliderUpload.single('image'),
  async (req, res) => {
    const file = req.file;

    try {
      if (!file) {
        return res.status(400).json({ error: 'Select a valid image.' });
      }

      const filename = makeFilename(file);
      const key = `media/gallery/slider/${filename}`;

      await s3.send(new PutObjectCommand({
        Bucket: BUCKET,
        Key: key,
        Body: fs.createReadStream(file.path),
        ContentLength: file.size,
        ContentType: file.mimetype
      }));

      const current = await getSettings();
      const slide = {
        id: crypto.randomUUID(),
        title: String(req.body.title || file.originalname || 'Featured').trim().slice(0, 100) || 'Featured',
        category: String(req.body.category || 'Custom').trim().slice(0, 40) || 'Custom',
        description: String(req.body.description || '').trim().slice(0, 300),
        imageUrl: `/media/gallery/slider/${filename}`,
        createdAt: new Date().toISOString()
      };

      const updated = {
        ...current,
        sliderSlides: sanitizeSliderSlides([slide, ...current.sliderSlides])
      };

      await saveSettings(updated);
      res.json({ success: true, slide, sliderSlides: updated.sliderSlides });
    } catch (error) {
      console.error('Slider upload error:', error);
      res.status(500).json({ error: 'Could not upload slider image.' });
    } finally {
      cleanFile(file);
    }
  }
);

// Admin: delete slider-only image
app.delete('/api/admin/slider/slides/:id', requireAdmin, async (req, res) => {
  try {
    const current = await getSettings();
    const target = current.sliderSlides.find(s => s.id === req.params.id);

    if (!target) {
      return res.status(404).json({ error: 'Slide not found.' });
    }

    const updated = {
      ...current,
      sliderSlides: current.sliderSlides.filter(s => s.id !== req.params.id)
    };

    await saveSettings(updated);

    const key = getStorageKeyFromUrl(target.imageUrl);
    if (key) {
      await s3.send(new DeleteObjectCommand({
        Bucket: BUCKET,
        Key: key
      })).catch(console.error);
    }

    res.json({ success: true, sliderSlides: updated.sliderSlides });
  } catch (error) {
    console.error('Delete slider image error:', error);
    res.status(500).json({ error: 'Could not delete slider image.' });
  }
});

// Public movies
app.get('/api/movies', async (req, res) => {
  try {
    res.set('Cache-Control', 'no-store');

    const movies = await getMovies();

    res.json(movies.map(movie => ({
      ...movie,
      category: movie.category || movie.genre || 'Other'
    })));
  } catch (error) {
    console.error('Movie list error:', error);
    res.status(500).json({ error: 'Could not load movies.' });
  }
});

// Upload movie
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

      res.json({ success: true, movie });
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

// Edit movie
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
        return res.status(404).json({ error: 'Movie not found.' });
      }

      const movie = movies[index];
      const title = String(req.body.title || '').trim();

      if (!title || title.length > 100) {
        return res.status(400).json({
          error: 'Please enter a valid movie title.'
        });
      }

      const category = await cleanCategory(
        req.body.category || req.body.genre || movie.category || movie.genre
      );

      movie.title = title;
      movie.category = category;
      movie.genre = category;
      movie.description = String(
        req.body.description || ''
      ).slice(0, 1000);

      let oldPoster = null;

      if (poster) {
        const newPosterUrl = await uploadToStorage(
          poster, 'posters', category
        );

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

      res.json({ success: true, movie });
    } catch (error) {
      console.error('Edit movie error:', error);
      res.status(500).json({ error: 'Could not update movie.' });
    } finally {
      cleanFile(poster);
    }
  }
);

// Delete movie
app.delete('/api/movies/:id', requireAdmin, async (req, res) => {
  try {
    const movies = await getMovies();

    const movie = movies.find(
      item => item.id === req.params.id
    );

    if (!movie) {
      return res.status(404).json({ error: 'Movie not found.' });
    }

    const updated = movies.filter(
      item => item.id !== req.params.id
    );

    await saveMovies(updated);

    for (const url of [movie.videoUrl, movie.posterUrl]) {
      const key = getStorageKeyFromUrl(url);

      if (key) {
        await s3.send(new DeleteObjectCommand({
          Bucket: BUCKET,
          Key: key
        })).catch(console.error);
      }
    }

    res.json({ success: true });
  } catch (error) {
    console.error('Delete error:', error);
    res.status(500).json({ error: 'Could not delete movie.' });
  }
});

// Stream media from Tigris
app.get('/media/:type/*', async (req, res) => {
  try {
    const type = req.params.type;
    const parts = String(req.params[0] || '').split('/');

    if (!['videos', 'posters', 'gallery'].includes(type)) {
      return res.sendStatus(404);
    }

    if (type === 'videos') {
      const settings = await getSettings();

      if (
        settings.requireVisitorLogin &&
        !req.session?.isAdmin &&
        !req.session?.visitorId
      ) {
        return res.status(401).send('Please log in to watch videos.');
      }

      if (req.session?.visitorId) {
        const visitors = await getVisitors();
        const visitor = visitors.find(
          item => item.id === req.session.visitorId
        );

        if (!visitor || visitor.active === false) {
          req.session.visitorId = null;
          return res.status(401).send('Your account is disabled. Please log in again.');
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

    if (
      category &&
      !/^[a-z0-9-]{1,40}$/.test(category)
    ) {
      return res.sendStatus(404);
    }

    if (!/^[a-zA-Z0-9-]+\.[a-zA-Z0-9]+$/.test(filename)) {
      return res.sendStatus(404);
    }

    const key = category
      ? `media/${type}/${category}/${filename}`
      : `media/${type}/${filename}`;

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
    res.set('Cache-Control', 'public, max-age=86400');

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
    if (isMissing(error)) return res.sendStatus(404);

    if (error.$metadata?.httpStatusCode === 416) {
      return res.status(416).end();
    }

    console.error('Media error:', error);

    if (!res.headersSent) res.sendStatus(500);
  }
});

// Upload & JSON error handler
app.use((err, req, res, next) => {
  if (err instanceof multer.MulterError) {
    return res.status(400).json({ error: err.message });
  }

  if (err?.type === 'entity.parse.failed') {
    return res.status(400).json({ error: 'Invalid JSON body.' });
  }

  console.error('Unhandled error:', err);
  if (!res.headersSent) {
    res.status(500).json({ error: 'Internal server error.' });
  }
});

app.listen(PORT, () => {
  console.log(`CineFlix running on port ${PORT}`);
});
