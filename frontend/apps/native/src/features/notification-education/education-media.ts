/** Metro resolves these static, bundled assets without a network URL. */
export const educationMedia = {
  share: {
    video: require('./assets/share-setup.mp4'),
    poster: require('./assets/share-setup-poster.png'),
  },
  galaxyShare: {
    video: require('./assets/galaxy-share-setup-final.mp4'),
    poster: require('./assets/galaxy-share-setup-poster.png'),
  },
  notification: {
    video: require('./assets/notification-preview.mp4'),
    poster: require('./assets/notification-poster.png'),
  },
} as const;
