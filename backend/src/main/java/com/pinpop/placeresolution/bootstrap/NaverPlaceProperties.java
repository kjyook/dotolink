package com.pinpop.placeresolution.bootstrap;


/** Explicit default-off configuration. Producer activation is independent of server-owned processing policy. */
public final class NaverPlaceProperties {
    private boolean enabled;private String localClientId="",localClientSecret="",geocodeClientId="",geocodeClientSecret="",tavilyApiKey="";
    public boolean isEnabled(){return enabled;}public void setEnabled(boolean value){enabled=value;}
    public String getLocalClientId(){return localClientId;}public void setLocalClientId(String value){localClientId=value;}
    public String getLocalClientSecret(){return localClientSecret;}public void setLocalClientSecret(String value){localClientSecret=value;}
    public String getGeocodeClientId(){return geocodeClientId;}public void setGeocodeClientId(String value){geocodeClientId=value;}
    public String getGeocodeClientSecret(){return geocodeClientSecret;}public void setGeocodeClientSecret(String value){geocodeClientSecret=value;}
    public String getTavilyApiKey(){return tavilyApiKey;}public void setTavilyApiKey(String value){tavilyApiKey=value;}
    @Override public String toString(){return "NaverPlaceSettings[redacted]";}
}
