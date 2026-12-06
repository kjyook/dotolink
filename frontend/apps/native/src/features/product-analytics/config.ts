export type MixpanelRegion = 'us' | 'eu' | 'in';

export function measurementConfig(
  input: Readonly<{
    platform: string;
    mixpanelToken?: string;
    mixpanelRegion?: string;
    tenjinIosKey?: string;
    tenjinAndroidKey?: string;
  }>,
) {
  const platform: 'ios' | 'android' | null =
    input.platform === 'ios' || input.platform === 'android' ? input.platform : null;
  const region = input.mixpanelRegion?.trim() || 'us';
  const serverURL =
    region === 'us'
      ? 'https://api.mixpanel.com'
      : region === 'eu'
        ? 'https://api-eu.mixpanel.com'
        : region === 'in'
          ? 'https://api-in.mixpanel.com'
          : null;
  return {
    platform,
    mixpanelToken: platform && serverURL ? input.mixpanelToken?.trim() || null : null,
    serverURL,
    tenjinKey:
      platform === 'ios'
        ? input.tenjinIosKey?.trim() || null
        : platform === 'android'
          ? input.tenjinAndroidKey?.trim() || null
          : null,
  };
}
