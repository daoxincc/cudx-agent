export default {
  dynamic: {
    defaultTitle: 'Dynamic Route Page',
    subtitlePrefix: 'Route dynamically generated from backend menu configuration: ',
    componentKeyLabel: 'Component Key: ',
    authorizedButtonsTitle: 'Authorized button permissions for this menu (controlled by AuthPermission):'
  },
  iframe: {
    defaultTitle: 'External Page',
    openExternal: 'Open in New Tab',
    loadingText: 'Loading external page...',
    emptyDesc: 'Invalid or missing external URL. Please configure a URL starting with http:// or https:// in Menu Management.'
  }
} as const
