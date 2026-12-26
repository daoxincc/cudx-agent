export default {
  callback: {
    missingCode: 'Missing OAuth2 authorization code. Please initiate login again.',
    authFailedDefault: 'OAuth2 callback authentication failed. Please log in again.',
    resultTitle: 'OAuth2 Authentication Failed',
    backToLogin: 'Back to Login',
    loadingHint: 'Completing OAuth2 token exchange and initializing permissions...'
  },
  noOrg: {
    activatedOrg: 'Activated organization "{name}"',
    noAvailableOrg: 'No available organization found. Please contact an administrator to assign one.',
    refreshFailed: 'Failed to refresh organization status',
    loggedOut: 'Logged out',
    titleNoMenus: 'No Accessible Menus',
    titleNoOrg: 'Organization Assignment Required',
    descNoMenus: 'No visible menus are configured under the active organization "{orgName}". Please contact your administrator for role permissions.',
    descNoOrg: 'Your account is not associated with any active organization (or your organization has been disabled). Click below to re-enter once assigned.',
    recheck: 'Recheck',
    logout: 'Sign Out'
  }
} as const
