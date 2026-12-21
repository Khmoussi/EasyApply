package com.example.EasyApply.sources.data;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * Response from GET /linkedin/job-search
 *
 * @see <a href="https://docs.harvestapi.io/linkedin-api-reference/job/search">Search Jobs</a>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class HarvestJobSearchResponse {
    private List<HarvestJobShort> elements;
    private Pagination pagination;
    private String status;
    private String error;

    public List<HarvestJobShort> getElements() {
        return elements;
    }

    public void setElements(List<HarvestJobShort> elements) {
        this.elements = elements;
    }

    public Pagination getPagination() {
        return pagination;
    }

    public void setPagination(Pagination pagination) {
        this.pagination = pagination;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getError() {
        return error;
    }

    public void setError(String error) {
        this.error = error;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Pagination {
        private int totalPages;
        private int totalElements;
        private int pageNumber;
        private int previousElements;
        private int pageSize;
        private String paginationToken;

        public int getTotalPages() {
            return totalPages;
        }

        public void setTotalPages(int totalPages) {
            this.totalPages = totalPages;
        }

        public int getTotalElements() {
            return totalElements;
        }

        public void setTotalElements(int totalElements) {
            this.totalElements = totalElements;
        }

        public int getPageNumber() {
            return pageNumber;
        }

        public void setPageNumber(int pageNumber) {
            this.pageNumber = pageNumber;
        }

        public int getPreviousElements() {
            return previousElements;
        }

        public void setPreviousElements(int previousElements) {
            this.previousElements = previousElements;
        }

        public int getPageSize() {
            return pageSize;
        }

        public void setPageSize(int pageSize) {
            this.pageSize = pageSize;
        }

        public String getPaginationToken() {
            return paginationToken;
        }

        public void setPaginationToken(String paginationToken) {
            this.paginationToken = paginationToken;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class HarvestJobShort {
        private String id;
        private String url;
        private String title;
        private String postedDate;
        private JobCompany company;
        private JobLocation location;
        private Boolean easyApply;

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = url;
        }

        public String getTitle() {
            return title;
        }

        public void setTitle(String title) {
            this.title = title;
        }

        public String getPostedDate() {
            return postedDate;
        }

        public void setPostedDate(String postedDate) {
            this.postedDate = postedDate;
        }

        public JobCompany getCompany() {
            return company;
        }

        public void setCompany(JobCompany company) {
            this.company = company;
        }

        public JobLocation getLocation() {
            return location;
        }

        public void setLocation(JobLocation location) {
            this.location = location;
        }

        public Boolean getEasyApply() {
            return easyApply;
        }

        public void setEasyApply(Boolean easyApply) {
            this.easyApply = easyApply;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class JobCompany {
        private String name;
        private String universalName;
        private String linkedinUrl;

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getUniversalName() {
            return universalName;
        }

        public void setUniversalName(String universalName) {
            this.universalName = universalName;
        }

        public String getLinkedinUrl() {
            return linkedinUrl;
        }

        public void setLinkedinUrl(String linkedinUrl) {
            this.linkedinUrl = linkedinUrl;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class JobLocation {
        private String linkedinText;

        public String getLinkedinText() {
            return linkedinText;
        }

        public void setLinkedinText(String linkedinText) {
            this.linkedinText = linkedinText;
        }
    }
}
